FROM node:20-alpine
RUN apk add --no-cache openssl curl \
    && addgroup -S stubs && adduser -S stubs -G stubs
WORKDIR /app
COPY --chown=stubs:stubs server.js /app/server.js
USER stubs
EXPOSE 8095
CMD ["node", "/app/server.js"]
