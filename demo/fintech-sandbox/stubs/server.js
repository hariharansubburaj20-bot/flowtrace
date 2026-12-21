'use strict';

const http = require('node:http');
const crypto = require('node:crypto');
const { execFileSync } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const zlib = require('node:zlib');
const { URL } = require('node:url');

const PORT = Number(process.env.PORT || 8095);
const INTERNAL_BASE_URL = process.env.STUBS_INTERNAL_URL || `http://demo-stubs:${PORT}`;
const PUBLIC_BASE_URL = process.env.STUBS_PUBLIC_URL || `http://localhost:${PORT}`;

// 1. Generate RSA-2048 keys for OIDC RS256 and self-signed X.509 certificate for SAML XMLDSig
const { privateKey: oidcPrivateKey, publicKey: oidcPublicKey } = crypto.generateKeyPairSync('rsa', {
  modulusLength: 2048,
});
const publicJwk = oidcPublicKey.export({ format: 'jwk' });
const jwksPayload = {
  keys: [
    {
      ...publicJwk,
      kid: 'demo-oidc-key-1',
      use: 'sig',
      alg: 'RS256',
    },
  ],
};

function generateSamlKeypairAndCert() {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'ft-saml-'));
  const keyPath = path.join(tmpDir, 'saml.key');
  const certPath = path.join(tmpDir, 'saml.crt');
  execFileSync('openssl', [
    'req', '-x509', '-nodes', '-days', '365',
    '-newkey', 'rsa:2048',
    '-keyout', keyPath,
    '-out', certPath,
    '-subj', '/CN=demo-saml-idp/O=FlowTrace Demo/C=US',
  ], { stdio: 'ignore' });
  const keyPem = fs.readFileSync(keyPath, 'utf8');
  const certPem = fs.readFileSync(certPath, 'utf8');
  fs.rmSync(tmpDir, { recursive: true, force: true });
  const certBody = certPem
    .replace(/-----BEGIN CERTIFICATE-----/g, '')
    .replace(/-----END CERTIFICATE-----/g, '')
    .replace(/\s+/g, '');
  return { keyPem, certPem, certBody };
}

const samlKeys = generateSamlKeypairAndCert();

// Bounded in-memory stores
const authCodes = new Map();
const recentWebhooks = [];
const recentIssues = [];
let issueCounter = 100;

function pushBounded(arr, item, max = 100) {
  arr.unshift(item);
  if (arr.length > max) arr.length = max;
}

function base64url(input) {
  return Buffer.from(input)
    .toString('base64')
    .replace(/=/g, '')
    .replace(/\+/g, '-')
    .replace(/\//g, '_');
}

function signIdToken({ sub, email, name, aud, nonce }) {
  const now = Math.floor(Date.now() / 1000);
  const header = { alg: 'RS256', typ: 'JWT', kid: 'demo-oidc-key-1' };
  const payload = {
    iss: INTERNAL_BASE_URL,
    sub,
    aud,
    email,
    email_verified: true,
    name,
    nonce,
    iat: now,
    exp: now + 3600,
  };
  const encodedHeader = base64url(JSON.stringify(header));
  const encodedPayload = base64url(JSON.stringify(payload));
  const signingInput = `${encodedHeader}.${encodedPayload}`;
  const signature = crypto.sign('RSA-SHA256', Buffer.from(signingInput), oidcPrivateKey);
  return `${signingInput}.${base64url(signature)}`;
}

function xmlEscape(str) {
  return String(str)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;');
}

function buildSignedSamlResponse({ issuer, audience, acsUrl, email, name }) {
  const now = new Date();
  const notBefore = new Date(now.getTime() - 30_000).toISOString();
  const notOnOrAfter = new Date(now.getTime() + 300_000).toISOString();
  const issueInstant = now.toISOString();
  const responseId = `_resp_${crypto.randomUUID().replace(/-/g, '')}`;
  const assertionId = `_assert_${crypto.randomUUID().replace(/-/g, '')}`;

  // Canonical assertion XML (without ds:Signature) using inclusive canonical attribute ordering
  const assertionCore =
    `<saml:Assertion xmlns:saml="urn:oasis:names:tc:SAML:2.0:assertion" ID="${assertionId}" IssueInstant="${issueInstant}" Version="2.0">` +
    `<saml:Issuer>${xmlEscape(issuer)}</saml:Issuer>` +
    `<saml:Subject>` +
    `<saml:NameID Format="urn:oasis:names:tc:SAML:1.1:nameid-format:emailAddress">${xmlEscape(email)}</saml:NameID>` +
    `<saml:SubjectConfirmation Method="urn:oasis:names:tc:SAML:2.0:cm:bearer">` +
    `<saml:SubjectConfirmationData NotOnOrAfter="${notOnOrAfter}" Recipient="${xmlEscape(acsUrl)}"></saml:SubjectConfirmationData>` +
    `</saml:SubjectConfirmation>` +
    `</saml:Subject>` +
    `<saml:Conditions NotBefore="${notBefore}" NotOnOrAfter="${notOnOrAfter}">` +
    `<saml:AudienceRestriction><saml:Audience>${xmlEscape(audience)}</saml:Audience></saml:AudienceRestriction>` +
    `</saml:Conditions>` +
    `<saml:AttributeStatement>` +
    `<saml:Attribute Name="email"><saml:AttributeValue>${xmlEscape(email)}</saml:AttributeValue></saml:Attribute>` +
    `<saml:Attribute Name="name"><saml:AttributeValue>${xmlEscape(name)}</saml:AttributeValue></saml:Attribute>` +
    `</saml:AttributeStatement>` +
    `</saml:Assertion>`;

  const digestValue = crypto.createHash('sha256').update(assertionCore, 'utf8').digest('base64');

  const signedInfo =
    `<ds:SignedInfo xmlns:ds="http://www.w3.org/2000/09/xmldsig#">` +
    `<ds:CanonicalizationMethod Algorithm="http://www.w3.org/2001/10/xml-exc-c14n#"></ds:CanonicalizationMethod>` +
    `<ds:SignatureMethod Algorithm="http://www.w3.org/2001/04/xmldsig-more#rsa-sha256"></ds:SignatureMethod>` +
    `<ds:Reference URI="#${assertionId}">` +
    `<ds:Transforms>` +
    `<ds:Transform Algorithm="http://www.w3.org/2000/09/xmldsig#enveloped-signature"></ds:Transform>` +
    `<ds:Transform Algorithm="http://www.w3.org/2001/10/xml-exc-c14n#"></ds:Transform>` +
    `</ds:Transforms>` +
    `<ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"></ds:DigestMethod>` +
    `<ds:DigestValue>${digestValue}</ds:DigestValue>` +
    `</ds:Reference>` +
    `</ds:SignedInfo>`;

  const signatureValue = crypto.sign('RSA-SHA256', Buffer.from(signedInfo, 'utf8'), samlKeys.keyPem).toString('base64');

  const signatureXml =
    `<ds:Signature xmlns:ds="http://www.w3.org/2000/09/xmldsig#">` +
    signedInfo +
    `<ds:SignatureValue>${signatureValue}</ds:SignatureValue>` +
    `<ds:KeyInfo><ds:X509Data><ds:X509Certificate>${samlKeys.certBody}</ds:X509Certificate></ds:X509Data></ds:KeyInfo>` +
    `</ds:Signature>`;

  const signedAssertion = assertionCore.replace(
    `</saml:Issuer>`,
    `</saml:Issuer>${signatureXml}`
  );

  const responseXml =
    `<samlp:Response xmlns:samlp="urn:oasis:names:tc:SAML:2.0:protocol" xmlns:saml="urn:oasis:names:tc:SAML:2.0:assertion" ID="${responseId}" Version="2.0" IssueInstant="${issueInstant}" Destination="${xmlEscape(acsUrl)}">` +
    `<saml:Issuer>${xmlEscape(issuer)}</saml:Issuer>` +
    `<samlp:Status><samlp:StatusCode Value="urn:oasis:names:tc:SAML:2.0:status:Success"/></samlp:Status>` +
    signedAssertion +
    `</samlp:Response>`;

  return Buffer.from(responseXml, 'utf8').toString('base64');
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on('data', (chunk) => {
      size += chunk.length;
      if (size > 2 * 1024 * 1024) {
        reject(new Error('Body too large'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

function sendJson(res, status, data) {
  const body = JSON.stringify(data);
  res.writeHead(status, {
    'Content-Type': 'application/json',
    'Content-Length': Buffer.byteLength(body),
  });
  res.end(body);
}

const server = http.createServer(async (req, res) => {
  try {
    const reqUrl = new URL(req.url, `http://${req.headers.host || 'localhost'}`);
    const pathname = reqUrl.pathname;

    if (req.method === 'GET' && pathname === '/health') {
      return sendJson(res, 200, { status: 'UP', service: 'flowtrace-demo-stubs' });
    }

    // --- OIDC Stub ---
    if (req.method === 'GET' && pathname === '/.well-known/openid-configuration') {
      return sendJson(res, 200, {
        issuer: INTERNAL_BASE_URL,
        authorization_endpoint: `${PUBLIC_BASE_URL}/oauth/authorize`,
        token_endpoint: `${INTERNAL_BASE_URL}/oauth/token`,
        jwks_uri: `${INTERNAL_BASE_URL}/.well-known/jwks.json`,
        response_types_supported: ['code'],
        subject_types_supported: ['public'],
        id_token_signing_alg_values_supported: ['RS256'],
      });
    }

    if (req.method === 'GET' && pathname === '/.well-known/jwks.json') {
      return sendJson(res, 200, jwksPayload);
    }

    if (req.method === 'GET' && pathname === '/oauth/authorize') {
      const redirectUri = reqUrl.searchParams.get('redirect_uri') || 'http://localhost/v1/auth/sso/oidc/fintech-demo-corp/callback';
      const state = reqUrl.searchParams.get('state') || '';
      const nonce = reqUrl.searchParams.get('nonce') || '';
      const clientId = reqUrl.searchParams.get('client_id') || 'flowtrace-demo-client';
      const email = reqUrl.searchParams.get('email') || 'sso.engineer@fintech-sandbox.local';
      const name = reqUrl.searchParams.get('name') || 'FinTech SSO Engineer';

      const code = `code_${crypto.randomBytes(12).toString('hex')}`;
      authCodes.set(code, {
        clientId,
        nonce,
        email,
        name,
        sub: `oidc-${Buffer.from(email).toString('hex').slice(0, 12)}`,
        createdAt: Date.now(),
      });
      if (authCodes.size > 500) {
        const oldestKey = authCodes.keys().next().value;
        authCodes.delete(oldestKey);
      }

      const target = new URL(redirectUri);
      target.searchParams.set('code', code);
      if (state) target.searchParams.set('state', state);
      res.writeHead(302, { Location: target.toString() });
      return res.end();
    }

    if (req.method === 'POST' && pathname === '/oauth/token') {
      const raw = await readBody(req);
      const params = new URLSearchParams(raw);
      const code = params.get('code');
      const stored = authCodes.get(code);
      if (!stored) {
        return sendJson(res, 400, { error: 'invalid_grant', error_description: 'Unknown or expired code' });
      }
      authCodes.delete(code);
      const idToken = signIdToken({
        sub: stored.sub,
        email: stored.email,
        name: stored.name,
        aud: params.get('client_id') || stored.clientId,
        nonce: stored.nonce,
      });
      return sendJson(res, 200, {
        access_token: `at_${crypto.randomBytes(16).toString('hex')}`,
        token_type: 'Bearer',
        expires_in: 3600,
        id_token: idToken,
      });
    }

    // --- SAML Stub ---
    if (req.method === 'GET' && pathname === '/saml/cert') {
      res.writeHead(200, { 'Content-Type': 'application/x-pem-file' });
      return res.end(samlKeys.certPem);
    }

    if (req.method === 'GET' && pathname === '/saml/sso') {
      const relayState = reqUrl.searchParams.get('RelayState') || '';
      const samlRequestB64 = reqUrl.searchParams.get('SAMLRequest') || '';
      let acsUrl = reqUrl.searchParams.get('acs') || 'http://localhost/v1/auth/sso/saml/fintech-demo-corp/acs';
      let audience = reqUrl.searchParams.get('audience') || 'http://localhost';

      if (samlRequestB64) {
        try {
          const inflated = zlib.inflateRawSync(Buffer.from(samlRequestB64, 'base64')).toString('utf8');
          const acsMatch = inflated.match(/AssertionConsumerServiceURL="([^"]+)"/);
          const issuerMatch = inflated.match(/<saml:Issuer>([^<]+)<\/saml:Issuer>/);
          if (acsMatch) acsUrl = acsMatch[1];
          if (issuerMatch) audience = issuerMatch[1];
        } catch {
          // keep fallback acsUrl/audience
        }
      }

      const email = reqUrl.searchParams.get('email') || 'saml.qa@fintech-sandbox.local';
      const name = reqUrl.searchParams.get('name') || 'FinTech SAML QA';
      const samlResponse = buildSignedSamlResponse({
        issuer: `${INTERNAL_BASE_URL}/saml`,
        audience,
        acsUrl,
        email,
        name,
      });

      const html = `<!doctype html><html><body>
<form id="samlForm" method="POST" action="${xmlEscape(acsUrl)}">
  <input type="hidden" name="SAMLResponse" value="${xmlEscape(samlResponse)}" />
  <input type="hidden" name="RelayState" value="${xmlEscape(relayState)}" />
  <button type="submit">Continue to FlowTrace</button>
</form>
<script>document.getElementById('samlForm').submit();</script>
</body></html>`;
      res.writeHead(200, { 'Content-Type': 'text/html' });
      return res.end(html);
    }

    // --- Issue Tracker Stubs ---
    if (req.method === 'POST' && pathname === '/jira/rest/api/3/issue') {
      const raw = await readBody(req);
      const body = JSON.parse(raw || '{}');
      const num = ++issueCounter;
      const key = `FT-${num}`;
      const url = `${PUBLIC_BASE_URL}/jira/browse/${key}`;
      pushBounded(recentIssues, { provider: 'JIRA', key, url, body, createdAt: new Date().toISOString() });
      return sendJson(res, 201, { id: String(10000 + num), key, url });
    }

    if (req.method === 'POST' && pathname === '/linear/graphql') {
      const raw = await readBody(req);
      const body = JSON.parse(raw || '{}');
      const num = ++issueCounter;
      const identifier = `ENG-${num}`;
      const url = `${PUBLIC_BASE_URL}/linear/issue/${identifier}`;
      pushBounded(recentIssues, { provider: 'LINEAR', key: identifier, url, body, createdAt: new Date().toISOString() });
      return sendJson(res, 200, {
        data: {
          issueCreate: {
            success: true,
            issue: { id: crypto.randomUUID(), identifier, url },
          },
        },
      });
    }

    const ghMatch = pathname.match(/^\/github\/repos\/([^/]+)\/([^/]+)\/issues$/);
    if (req.method === 'POST' && ghMatch) {
      const raw = await readBody(req);
      const body = JSON.parse(raw || '{}');
      const num = ++issueCounter;
      const htmlUrl = `${PUBLIC_BASE_URL}/github/${ghMatch[1]}/${ghMatch[2]}/issues/${num}`;
      pushBounded(recentIssues, { provider: 'GITHUB', key: `#${num}`, url: htmlUrl, body, createdAt: new Date().toISOString() });
      return sendJson(res, 201, { id: 50000 + num, number: num, html_url: htmlUrl });
    }

    if (req.method === 'GET' && pathname === '/issues/recent') {
      return sendJson(res, 200, recentIssues);
    }

    // --- Incident Webhook Sink ---
    if (req.method === 'POST' && pathname === '/webhooks/incident') {
      const raw = await readBody(req);
      let parsed = raw;
      try { parsed = JSON.parse(raw); } catch { /* keep raw */ }
      pushBounded(recentWebhooks, {
        receivedAt: new Date().toISOString(),
        signature: req.headers['x-flowtrace-signature-256'] || null,
        payload: parsed,
      });
      return sendJson(res, 200, { received: true });
    }

    if (req.method === 'GET' && pathname === '/webhooks/recent') {
      return sendJson(res, 200, recentWebhooks);
    }

    sendJson(res, 404, { error: 'Not Found', path: pathname });
  } catch (err) {
    sendJson(res, 500, { error: err.message || 'Internal Error' });
  }
});

server.listen(PORT, '0.0.0.0', () => {
  console.log(`FlowTrace demo-stubs listening on :${PORT}`);
});
