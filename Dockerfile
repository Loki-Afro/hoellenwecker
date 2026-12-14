FROM python:3.13-alpine
LABEL org.opencontainers.image.title="hoellenwecker" \
      org.opencontainers.image.source="https://github.com/Loki-Afro/hoellenwecker" \
      org.opencontainers.image.licenses="MIT"
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1
RUN addgroup -g 10001 hoellenwecker \
    && adduser -D -H -u 10001 -G hoellenwecker hoellenwecker \
    && mkdir /data \
    && chown 10001:10001 /data
WORKDIR /app
COPY server/main.py server/state.py ./
USER 10001:10001
CMD ["python", "main.py"]
