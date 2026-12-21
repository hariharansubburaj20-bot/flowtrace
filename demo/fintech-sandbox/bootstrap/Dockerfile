FROM alpine:3.20
RUN apk add --no-cache curl jq \
    && addgroup -S bootstrap && adduser -S bootstrap -G bootstrap \
    && mkdir -p /bootstrap && chown bootstrap:bootstrap /bootstrap
COPY bootstrap.sh /usr/local/bin/bootstrap.sh
RUN sed -i 's/\r$//' /usr/local/bin/bootstrap.sh && chmod +x /usr/local/bin/bootstrap.sh
USER bootstrap
ENTRYPOINT ["/bin/sh", "/usr/local/bin/bootstrap.sh"]
