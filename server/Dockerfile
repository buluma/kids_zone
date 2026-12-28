# The same version as .bun-version. There are no runtime dependencies to install.
FROM oven/bun:1.4.5-alpine
WORKDIR /app
COPY package.json ./
COPY src ./src
RUN mkdir /data && chown bun:bun /data
USER bun
ENV HOST=0.0.0.0 KIDSZONE_DB=/data/kidszone.db
VOLUME /data
EXPOSE 8790 8791
HEALTHCHECK --interval=60s --timeout=5s --start-period=10s \
  CMD wget -qO- http://127.0.0.1:8790/health && wget -qO- http://127.0.0.1:8791/health
CMD ["bun", "src/index.ts"]
