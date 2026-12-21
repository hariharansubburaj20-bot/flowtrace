FROM alpine:3.20
RUN apk add --no-cache curl jq
COPY bootstrap.sh /usr/local/bin/bootstrap.sh
RUN sed -i 's/\r$//' /usr/local/bin/bootstrap.sh && chmod +x /usr/local/bin/bootstrap.sh
ENTRYPOINT ["/bin/sh", "/usr/local/bin/bootstrap.sh"]
