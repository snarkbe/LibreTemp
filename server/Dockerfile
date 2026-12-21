FROM python:3.12-alpine
# tzdata: IANA time zones for the per-period (morning/day/...) statistics
# Unraid convention: run as nobody:users (99:100)
RUN pip install --no-cache-dir tzdata && adduser -D -H -u 99 -G users libretemp \
    && mkdir /data && chown 99:100 /data
WORKDIR /app
COPY libretemp_server.py .
COPY web ./web
ENV LIBRETEMP_PORT=8080 PYTHONUNBUFFERED=1
VOLUME /data
EXPOSE 8080
USER 99:100
HEALTHCHECK --interval=60s --timeout=5s CMD wget -qO- http://127.0.0.1:8080/health || exit 1
ENTRYPOINT ["python", "libretemp_server.py"]
CMD ["serve"]
