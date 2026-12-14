FROM node:24-alpine
WORKDIR /app
COPY server.mjs .
ENV HOST=0.0.0.0 MOCK_PG_FILE=/data/payments.json
CMD ["node", "server.mjs"]
