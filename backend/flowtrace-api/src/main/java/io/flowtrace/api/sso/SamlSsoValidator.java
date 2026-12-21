package io.flowtrace.api.sso;

import io.flowtrace.api.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.crypto.dsig.Reference;
import javax.xml.crypto.dsig.XMLSignature;
import javax.xml.crypto.dsig.XMLSignatureFactory;
import javax.xml.crypto.dsig.dom.DOMValidateContext;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

@Component
public class SamlSsoValidator {

    private static final String SAML_PROTOCOL_NS = "urn:oasis:names:tc:SAML:2.0:protocol";
    private static final String SAML_ASSERTION_NS = "urn:oasis:names:tc:SAML:2.0:assertion";
    private static final String XMLDSIG_NS = "http://www.w3.org/2000/09/xmldsig#";
    private static final long CLOCK_SKEW_SECONDS = 30L;

    public String buildDeflatedAuthnRequest(String issuerEntityId, String acsUrl, String destinationUrl) {
        String requestId = "_" + UUID.randomUUID().toString().replace("-", "");
        String issueInstant = Instant.now().toString();
        String xml = """
                <samlp:AuthnRequest xmlns:samlp="urn:oasis:names:tc:SAML:2.0:protocol"
                    xmlns:saml="urn:oasis:names:tc:SAML:2.0:assertion"
                    ID="%s"
                    Version="2.0"
                    IssueInstant="%s"
                    Destination="%s"
                    AssertionConsumerServiceURL="%s"
                    ProtocolBinding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST">
                    <saml:Issuer>%s</saml:Issuer>
                    <samlp:NameIDPolicy Format="urn:oasis:names:tc:SAML:1.1:nameid-format:emailAddress" AllowCreate="true"/>
                </samlp:AuthnRequest>
                """.formatted(
                escapeXml(requestId),
                escapeXml(issueInstant),
                escapeXml(destinationUrl),
                escapeXml(acsUrl),
                escapeXml(issuerEntityId)
        );
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
            try (DeflaterOutputStream dos = new DeflaterOutputStream(baos, deflater)) {
                dos.write(xml.getBytes(StandardCharsets.UTF_8));
            }
            return Base64.getEncoder().encodeToString(baos.toByteArray());
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to build SAML AuthnRequest", ex);
        }
    }

    public SamlUserIdentity parseAndValidateResponse(
            SsoConfig config,
            String samlResponseBase64,
            Set<String> allowedAudiences) {

        if (samlResponseBase64 == null || samlResponseBase64.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SAML_RESPONSE_MISSING", "SAMLResponse parameter is required");
        }
        if (config.getJwksOrCertPem() == null || config.getJwksOrCertPem().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SAML_CERT_MISSING", "SAML IdP X.509 certificate is not configured");
        }

        byte[] xmlBytes;
        try {
            xmlBytes = Base64.getMimeDecoder().decode(samlResponseBase64.trim());
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SAML_ENCODING", "Invalid Base64 SAMLResponse");
        }

        Document doc = parseXmlSecurely(xmlBytes);
        Element root = doc.getDocumentElement();
        if (root == null || !"Response".equals(root.getLocalName()) || !SAML_PROTOCOL_NS.equals(root.getNamespaceURI())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SAML_RESPONSE", "Root element must be SAML 2.0 Response");
        }

        registerUniqueIdAttributes(doc);
        validateSuccessStatus(root);

        X509Certificate idpCert = parseX509Certificate(config.getJwksOrCertPem());
        Element verifiedAssertion = verifyXmlSignatureAndBindAssertion(doc, root, idpCert);

        validateIssuer(config, root, verifiedAssertion);
        validateConditions(verifiedAssertion, allowedAudiences);

        return extractIdentity(verifiedAssertion);
    }

    private static Document parseXmlSecurely(byte[] xmlBytes) {
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
            dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            dbf.setXIncludeAware(false);
            dbf.setExpandEntityReferences(false);
            dbf.setNamespaceAware(true);

            DocumentBuilder builder = dbf.newDocumentBuilder();
            return builder.parse(new ByteArrayInputStream(xmlBytes));
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SAML_XML", "Malformed or unsafe SAML XML payload: " + ex.getMessage());
        }
    }

    private static void registerUniqueIdAttributes(Document doc) {
        Set<String> seenIds = new HashSet<>();
        NodeList allElements = doc.getElementsByTagName("*");
        for (int i = 0; i < allElements.getLength(); i++) {
            Element el = (Element) allElements.item(i);
            if (el.hasAttribute("ID")) {
                String idVal = el.getAttribute("ID");
                if (idVal == null || idVal.isBlank() || !seenIds.add(idVal)) {
                    throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_DUPLICATE_ID", "Duplicate or blank XML ID attribute detected");
                }
                el.setIdAttribute("ID", true);
            }
        }
    }

    private static Element verifyXmlSignatureAndBindAssertion(Document doc, Element root, X509Certificate idpCert) {
        NodeList sigNodes = doc.getElementsByTagNameNS(XMLDSIG_NS, "Signature");
        if (sigNodes.getLength() == 0) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_SIGNATURE_MISSING", "SAMLResponse does not contain an XMLSignature");
        }

        XMLSignatureFactory sigFactory = XMLSignatureFactory.getInstance("DOM");
        Element boundAssertion = null;

        for (int i = 0; i < sigNodes.getLength(); i++) {
            Element sigElement = (Element) sigNodes.item(i);
            DOMValidateContext valContext = new DOMValidateContext(idpCert.getPublicKey(), sigElement);
            valContext.setProperty("org.jcp.xml.dsig.secureValidation", Boolean.TRUE);

            try {
                XMLSignature signature = sigFactory.unmarshalXMLSignature(valContext);
                if (!signature.validate(valContext)) {
                    continue;
                }

                @SuppressWarnings("unchecked")
                List<Reference> references = signature.getSignedInfo().getReferences();
                if (references == null || references.size() != 1) {
                    continue;
                }

                String uri = references.getFirst().getURI();
                if (uri == null || !uri.startsWith("#") || uri.length() < 2) {
                    continue;
                }

                String refId = uri.substring(1);
                Element signedTarget = doc.getElementById(refId);
                if (signedTarget == null) {
                    continue;
                }

                // XSW Protection:
                // 1. Verify signature element is directly enveloped inside the signed target
                if (sigElement.getParentNode() != signedTarget) {
                    continue;
                }

                // 2. If signed target is an Assertion, it MUST be the sole direct Assertion child of root <Response>
                if ("Assertion".equals(signedTarget.getLocalName()) && SAML_ASSERTION_NS.equals(signedTarget.getNamespaceURI())) {
                    List<Element> directAssertions = directChildren(root, SAML_ASSERTION_NS, "Assertion");
                    if (signedTarget.getParentNode() != root || directAssertions.size() != 1 || directAssertions.getFirst() != signedTarget) {
                        throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_XSW_DETECTED", "Signed SAML Assertion failed XSW structural binding");
                    }
                    boundAssertion = signedTarget;
                    break;
                }

                // 3. If signed target is the root <Response>, there must be exactly ONE direct child <Assertion>
                if (signedTarget == root) {
                    List<Element> directAssertions = directChildren(root, SAML_ASSERTION_NS, "Assertion");
                    if (directAssertions.size() != 1) {
                        throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_XSW_DETECTED", "Signed SAML Response must contain exactly one direct Assertion");
                    }
                    boundAssertion = directAssertions.getFirst();
                    break;
                }
            } catch (ApiException ex) {
                throw ex;
            } catch (Exception ex) {
                // Signature failed validation; try next or reject below
            }
        }

        if (boundAssertion == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_SIGNATURE_INVALID", "SAML XMLSignature verification failed");
        }
        return boundAssertion;
    }

    private static void validateSuccessStatus(Element root) {
        List<Element> statuses = directChildren(root, SAML_PROTOCOL_NS, "Status");
        if (!statuses.isEmpty()) {
            List<Element> codes = directChildren(statuses.getFirst(), SAML_PROTOCOL_NS, "StatusCode");
            if (!codes.isEmpty()) {
                String value = codes.getFirst().getAttribute("Value");
                if (value != null && !value.isBlank() && !"urn:oasis:names:tc:SAML:2.0:status:Success".equals(value)) {
                    throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_STATUS_FAILED", "SAML authentication failed with status: " + value);
                }
            }
        }
    }

    private static void validateIssuer(SsoConfig config, Element root, Element assertion) {
        String expectedIssuer = config.getIssuerUrl().trim();
        String assertionIssuer = firstDirectChildText(assertion, SAML_ASSERTION_NS, "Issuer");
        String responseIssuer = firstDirectChildText(root, SAML_ASSERTION_NS, "Issuer");

        String actualIssuer = assertionIssuer != null ? assertionIssuer : responseIssuer;
        if (actualIssuer == null || !expectedIssuer.equals(actualIssuer.trim())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_ISSUER_MISMATCH", "SAML Issuer does not match configured issuerUrl");
        }
    }

    private static void validateConditions(Element assertion, Set<String> allowedAudiences) {
        List<Element> conditionsList = directChildren(assertion, SAML_ASSERTION_NS, "Conditions");
        if (conditionsList.isEmpty()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_CONDITIONS_MISSING", "SAML Assertion missing Conditions element");
        }
        Element conditions = conditionsList.getFirst();
        Instant now = Instant.now();

        String notBeforeStr = conditions.getAttribute("NotBefore");
        if (notBeforeStr != null && !notBeforeStr.isBlank()) {
            Instant notBefore = parseSamlInstant(notBeforeStr, "NotBefore");
            if (now.plusSeconds(CLOCK_SKEW_SECONDS).isBefore(notBefore)) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_ASSERTION_NOT_YET_VALID", "SAML Assertion is not yet valid");
            }
        }

        String notOnOrAfterStr = conditions.getAttribute("NotOnOrAfter");
        if (notOnOrAfterStr == null || notOnOrAfterStr.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_EXPIRATION_MISSING", "SAML Conditions missing NotOnOrAfter");
        }
        Instant notOnOrAfter = parseSamlInstant(notOnOrAfterStr, "NotOnOrAfter");
        if (!now.minusSeconds(CLOCK_SKEW_SECONDS).isBefore(notOnOrAfter)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_ASSERTION_EXPIRED", "SAML Assertion has expired");
        }

        List<Element> audienceRestrictions = directChildren(conditions, SAML_ASSERTION_NS, "AudienceRestriction");
        if (audienceRestrictions.isEmpty()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_AUDIENCE_MISSING", "SAML Conditions missing AudienceRestriction");
        }
        boolean matched = false;
        for (Element ar : audienceRestrictions) {
            for (Element audEl : directChildren(ar, SAML_ASSERTION_NS, "Audience")) {
                String aud = audEl.getTextContent() != null ? audEl.getTextContent().trim() : "";
                if (allowedAudiences.contains(aud)) {
                    matched = true;
                    break;
                }
            }
        }
        if (!matched) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_AUDIENCE_MISMATCH", "SAML AudienceRestriction does not match FlowTrace SP");
        }
    }

    private static Instant parseSamlInstant(String raw, String fieldName) {
        try {
            return Instant.parse(raw.trim());
        } catch (DateTimeParseException ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_INVALID_TIMESTAMP", "Invalid " + fieldName + " timestamp in SAML Conditions");
        }
    }

    private static SamlUserIdentity extractIdentity(Element assertion) {
        String nameIdEmail = null;
        for (Element subject : directChildren(assertion, SAML_ASSERTION_NS, "Subject")) {
            nameIdEmail = firstDirectChildText(subject, SAML_ASSERTION_NS, "NameID");
            if (nameIdEmail != null && !nameIdEmail.isBlank()) {
                break;
            }
        }

        String attrEmail = null;
        String displayName = null;
        String firstName = null;
        String lastName = null;

        for (Element attrStmt : directChildren(assertion, SAML_ASSERTION_NS, "AttributeStatement")) {
            for (Element attr : directChildren(attrStmt, SAML_ASSERTION_NS, "Attribute")) {
                String name = attr.getAttribute("Name");
                String val = firstDirectChildText(attr, SAML_ASSERTION_NS, "AttributeValue");
                if (name == null || val == null || val.isBlank()) {
                    continue;
                }
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.equals("email") || lower.equals("mail") || lower.endsWith("/emailaddress")) {
                    attrEmail = val.trim();
                } else if (lower.equals("name") || lower.equals("displayname") || lower.endsWith("/name")) {
                    displayName = val.trim();
                } else if (lower.equals("givenname") || lower.equals("first_name") || lower.endsWith("/givenname")) {
                    firstName = val.trim();
                } else if (lower.equals("surname") || lower.equals("sn") || lower.equals("last_name") || lower.endsWith("/surname")) {
                    lastName = val.trim();
                }
            }
        }

        String email = (attrEmail != null && attrEmail.contains("@")) ? attrEmail : nameIdEmail;
        if (email == null || email.isBlank() || !email.contains("@")) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SAML_EMAIL_MISSING", "SAML Assertion does not contain a valid email");
        }
        email = email.trim();

        if (displayName == null) {
            if (firstName != null) {
                displayName = lastName != null ? firstName + " " + lastName : firstName;
            } else {
                displayName = email.substring(0, email.indexOf('@'));
            }
        }

        return new SamlUserIdentity(email, displayName);
    }

    private static X509Certificate parseX509Certificate(String pem) {
        try {
            String clean = pem
                    .replace("-----BEGIN CERTIFICATE-----", "")
                    .replace("-----END CERTIFICATE-----", "")
                    .replaceAll("\\s+", "");
            byte[] der = Base64.getDecoder().decode(clean);
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            return (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(der));
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SAML_CERT", "Failed to parse IdP X.509 certificate: " + ex.getMessage());
        }
    }

    private static List<Element> directChildren(Element parent, String ns, String localName) {
        List<Element> result = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element el && localName.equals(el.getLocalName()) && ns.equals(el.getNamespaceURI())) {
                result.add(el);
            }
        }
        return result;
    }

    private static String firstDirectChildText(Element parent, String ns, String localName) {
        List<Element> els = directChildren(parent, ns, localName);
        if (els.isEmpty()) {
            return null;
        }
        String text = els.getFirst().getTextContent();
        return text != null && !text.isBlank() ? text.trim() : null;
    }

    private static String escapeXml(String s) {
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    public record SamlUserIdentity(String email, String fullName) {
    }
}
