FROM node:20-alpine
RUN apk add --no-cache openssl curl
WORKDIR /app
COPY server.js /app/server.js
EXPOSE 8095
CMD ["node", "/app/server.js"]
