FROM alpine:3.23.3@sha256:25109184c71bdad752c8312a8623239686a9a2071e8825f20acb8f2198c3f659

RUN apk add --no-cache ffmpeg=8.0.1-r1 python3=3.12.16-r0
COPY worker.py media.py /opt/
WORKDIR /work
USER 10001:10001
CMD ["python3", "-B", "/opt/worker.py"]
