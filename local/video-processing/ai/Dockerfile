FROM python:3.12-slim-bookworm@sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64

WORKDIR /opt/ai
ENV OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=1 MPLCONFIGDIR=/tmp/matplotlib PYTHONDONTWRITEBYTECODE=1
COPY requirements.txt .
# MediaPipe declares the desktop cv2 distribution. Install only its headless equivalent.
RUN pip install --no-cache-dir --only-binary=:all: --no-deps -r requirements.txt \
    && python -c "import av, mediapipe"
RUN mkdir models && python -c "from urllib.request import urlretrieve; urlretrieve('https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/1/pose_landmarker_full.task', 'models/pose_landmarker_full.task')" \
    && echo '5134a3aad27a58b93da0088d431f366da362b44e3ccfbe3462b3827a839011b1  models/pose_landmarker_full.task' | sha256sum -c -
RUN apt-get update && apt-get install -y --no-install-recommends libegl1=1.6.0-1 libgles2=1.6.0-1 \
    && rm -rf /var/lib/apt/lists/*
COPY counter.json counter.py analyze.py worker.py test_counter.py test_video.py test_worker.py ./
USER 10001:10001
CMD ["python", "analyze.py"]
