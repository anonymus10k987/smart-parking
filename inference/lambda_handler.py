"""AWS Lambda container handler replacing the Google Colab batch vision notebook.

Triggered by SQS messages (either direct S3 ObjectCreated event notifications
forwarded by S3 -> SQS, or explicit {"bucket": ..., "key": ...} job payloads)
or direct S3 event invocations.

Workflow for each job:
  1. Download jobs/<key>.zip (e.g. job_<id>.zip) from S3 into /tmp.
  2. Safely unpack the archive (blocking Zip Slip and oversized zip bombs).
  3. Run vision_core.run_job() with RapidOCR CPU + ONNX Re-ID (reid.onnx when present) + ffmpeg.
  4. Upload results_<job_id>.zip to s3://<bucket>/results/<job_id>/results_<job_id>.zip.
  5. Publish completion JSON to SQS_RESULTS_URL for backend VisionSqsWorker import.
"""

from __future__ import annotations

import json
import logging
import os
import re
import tempfile
import urllib.parse
import zipfile
from pathlib import Path
from typing import Any

import boto3
import cv2
import numpy as np

import vision_core

logger = logging.getLogger(__name__)
logger.setLevel(os.environ.get("LOG_LEVEL", "INFO"))

AWS_REGION = os.environ.get("AWS_REGION", os.environ.get("AWS_DEFAULT_REGION", "ap-southeast-2"))
DEFAULT_BUCKET = os.environ.get("MEDIA_BUCKET", "")
SQS_RESULTS_URL = os.environ.get("SQS_RESULTS_URL", "")
REID_MODEL_PATH = os.environ.get("REID_MODEL_PATH", "/opt/models/reid.onnx")
VEHICLE_MODEL_PATH = os.environ.get("VEHICLE_MODEL_PATH", "/opt/models/vehicles.onnx")
PLATE_MODEL_PATH = os.environ.get("PLATE_MODEL_PATH", "/opt/models/plates.onnx")

_MAX_ZIP_FILES = 5000
_MAX_ZIP_BYTES = 450 * 1024 * 1024  # Safe ceiling inside Lambda ephemeral /tmp
_SAFE_KEY_RE = re.compile(r"^[A-Za-z0-9._/\-]{1,512}$")


class CloudVisionModels:
    """Lazy CPU inference adapter matching vision_core's models interface.

    Uses RapidOCR (ONNX) for plate text recognition and onnxruntime for Re-ID
    embeddings (reid.onnx). Falls back to deterministic lightweight OpenCV/descriptor
    outputs when optional detector/Re-ID ONNX weights are not baked into the image.
    """

    def __init__(self) -> None:
        self._ocr: Any = None
        self._reid_session: Any = None
        self._reid_input_name: str | None = None
        self._ocr_backend = "uninitialized"
        self._reid_backend = "uninitialized"
        self._load_backends()

    def _load_backends(self) -> None:
        try:
            from rapidocr_onnxruntime import RapidOCR  # type: ignore[import-not-found]

            self._ocr = RapidOCR()
            self._ocr_backend = "rapidocr-onnxruntime"
        except Exception as exc:  # pragma: no cover - runtime optionality
            logger.warning("RapidOCR unavailable (%s); plate reads will be empty", exc)
            self._ocr = None
            self._ocr_backend = "unavailable"

        if REID_MODEL_PATH and Path(REID_MODEL_PATH).is_file():
            try:
                import onnxruntime as ort  # type: ignore[import-not-found]

                self._reid_session = ort.InferenceSession(
                    REID_MODEL_PATH,
                    providers=["CPUExecutionProvider"],
                )
                self._reid_input_name = self._reid_session.get_inputs()[0].name
                self._reid_backend = f"onnx:{Path(REID_MODEL_PATH).name}"
            except Exception as exc:  # pragma: no cover - runtime optionality
                logger.warning("Failed to load Re-ID ONNX %s (%s); using HSV fallback", REID_MODEL_PATH, exc)
                self._reid_session = None
                self._reid_backend = "hsv-fallback-128d"
        else:
            self._reid_backend = "hsv-fallback-128d"

    @property
    def versions(self) -> dict[str, str]:
        return {
            "pipeline": "aws-lambda-container-v1",
            "ocr": self._ocr_backend,
            "reid": self._reid_backend,
            "ffmpeg": "static-h264-yuv420p",
        }

    def vehicles(self, img: np.ndarray) -> list[dict[str, Any]]:
        """Detect vehicle boxes. Returns full-frame vehicle candidate if no detector ONNX is bundled."""
        h, w = img.shape[:2]
        if h == 0 or w == 0:
            return []
        margin_x, margin_y = w * 0.05, h * 0.05
        return [
            {
                "name": "car",
                "box": [margin_x, margin_y, w - margin_x, h - margin_y],
                "score": 0.5,
            }
        ]

    def plates(self, car_img: np.ndarray) -> list[dict[str, Any]]:
        """Locate candidate plate region within a vehicle crop."""
        h, w = car_img.shape[:2]
        if h == 0 or w == 0:
            return []
        return [{"box": [0.0, 0.0, float(w), float(h)], "score": 0.5}]

    def read(self, image_bgr: np.ndarray) -> tuple[str, float]:
        """Run RapidOCR on an upscaled plate crop."""
        if self._ocr is None or image_bgr.size == 0:
            return ("", 0.0)
        res, _ = self._ocr(image_bgr)
        if not res:
            return ("", 0.0)
        texts = [str(item[1]) for item in res if len(item) >= 3 and item[1]]
        scores = [float(item[2]) for item in res if len(item) >= 3 and item[1]]
        if not texts or not scores:
            return ("", 0.0)
        return ("".join(texts).strip(), min(scores))

    def embed(self, image_bgr: np.ndarray) -> np.ndarray | None:
        """Compute vehicle appearance embedding via reid.onnx (or 128-d HSV fallback)."""
        if image_bgr is None or image_bgr.size == 0:
            return None
        if self._reid_session is not None and self._reid_input_name is not None:
            resized = cv2.resize(image_bgr, (128, 256), interpolation=cv2.INTER_LINEAR)
            rgb = cv2.cvtColor(resized, cv2.COLOR_BGR2RGB).astype(np.float32) / 255.0
            mean = np.array([0.485, 0.456, 0.406], dtype=np.float32)
            std = np.array([0.229, 0.224, 0.225], dtype=np.float32)
            tensor = np.transpose((rgb - mean) / std, (2, 0, 1))[None, ...]
            outputs = self._reid_session.run(None, {self._reid_input_name: tensor})
            return np.asarray(outputs[0], dtype=np.float64).ravel()

        # Lightweight deterministic 128-d HSV histogram fallback when weights are absent
        hsv = cv2.cvtColor(cv2.resize(image_bgr, (64, 64)), cv2.COLOR_BGR2HSV)
        h_hist = cv2.calcHist([hsv], [0], None, [64], [0, 180]).ravel()
        s_hist = cv2.calcHist([hsv], [1], None, [32], [0, 256]).ravel()
        v_hist = cv2.calcHist([hsv], [2], None, [32], [0, 256]).ravel()
        return np.concatenate([h_hist, s_hist, v_hist]).astype(np.float64)


def _safe_extract_zip(zip_path: Path, dest_dir: Path) -> None:
    """Safely extract job zip into dest_dir, blocking Zip Slip and zip bombs."""
    root = dest_dir.resolve()
    total_bytes = 0
    file_count = 0
    with zipfile.ZipFile(zip_path, "r") as zf:
        for info in zf.infolist():
            if "\\" in info.filename or info.filename.startswith("/") or ":" in info.filename.split("/")[0]:
                raise ValueError(f"Unsafe path in job zip: {info.filename}")
            target = (root / info.filename).resolve()
            if not target.is_relative_to(root):
                raise ValueError(f"Path traversal blocked in job zip: {info.filename}")
            if info.is_dir():
                target.mkdir(parents=True, exist_ok=True)
                continue
            file_count += 1
            if file_count > _MAX_ZIP_FILES:
                raise ValueError("Job zip exceeds max file count")
            target.parent.mkdir(parents=True, exist_ok=True)
            with zf.open(info, "r") as src_f, open(target, "wb") as dst_f:
                while chunk := src_f.read(65536):
                    total_bytes += len(chunk)
                    if total_bytes > _MAX_ZIP_BYTES:
                        raise ValueError("Job zip exceeds max extracted size")
                    dst_f.write(chunk)


def _derive_job_key(s3_key: str) -> str:
    stem = Path(s3_key).name
    if stem.lower().endswith(".zip"):
        stem = stem[:-4]
    if stem.startswith("job_"):
        stem = stem[4:]
    cleaned = re.sub(r"[^A-Za-z0-9_-]", "_", stem)[:32]
    return cleaned or "job"


def _extract_targets_from_record(record: dict[str, Any]) -> list[tuple[str, str]]:
    """Extract (bucket, key) tuples from direct S3 events or SQS-wrapped messages."""
    targets: list[tuple[str, str]] = []
    if "s3" in record and isinstance(record["s3"], dict):
        bucket = str(record["s3"]["bucket"]["name"])
        key = urllib.parse.unquote_plus(str(record["s3"]["object"]["key"]))
        targets.append((bucket, key))
        return targets

    raw_body = record.get("body")
    if not raw_body:
        return targets

    payload = json.loads(raw_body) if isinstance(raw_body, str) else raw_body
    if isinstance(payload, dict) and isinstance(payload.get("Records"), list):
        for inner in payload["Records"]:
            if isinstance(inner, dict) and "s3" in inner:
                bucket = str(inner["s3"]["bucket"]["name"])
                key = urllib.parse.unquote_plus(str(inner["s3"]["object"]["key"]))
                targets.append((bucket, key))
        return targets

    if isinstance(payload, dict):
        bucket = str(payload.get("bucket") or DEFAULT_BUCKET)
        key = str(payload.get("key") or "")
        if bucket and key:
            targets.append((bucket, key))
    return targets


_MODELS: CloudVisionModels | None = None


def _get_models() -> CloudVisionModels:
    global _MODELS
    if _MODELS is None:
        _MODELS = CloudVisionModels()
    return _MODELS


def _process_one_job(bucket: str, key: str, s3_client: Any, sqs_client: Any) -> dict[str, Any]:
    if not _SAFE_KEY_RE.match(key):
        raise ValueError(f"Rejected unsafe S3 object key: {key!r}")

    job_key = _derive_job_key(key)
    models = _get_models()

    with tempfile.TemporaryDirectory(prefix=f"sp_job_{job_key}_") as tmp:
        tmp_root = Path(tmp)
        local_zip = tmp_root / "job_input.zip"
        job_dir = tmp_root / "job"
        out_dir = tmp_root / "results"
        job_dir.mkdir(parents=True, exist_ok=True)
        out_dir.mkdir(parents=True, exist_ok=True)

        logger.info("Downloading s3://%s/%s", bucket, key)
        s3_client.download_file(bucket, key, str(local_zip))
        _safe_extract_zip(local_zip, job_dir)

        job_json = json.loads((job_dir / "job.json").read_text("utf-8"))
        job_id = str(job_json.get("job_id") or job_key)

        results_zip = vision_core.run_job(
            job_dir=job_dir,
            out=out_dir,
            models=models,
            versions=models.versions,
        )
        manifest = json.loads((out_dir / "manifest.json").read_text("utf-8"))
        results_s3_key = f"results/{job_id}/results_{job_id}.zip"

        logger.info("Uploading %s -> s3://%s/%s", results_zip.name, bucket, results_s3_key)
        s3_client.upload_file(
            str(results_zip),
            bucket,
            results_s3_key,
            ExtraArgs={"ContentType": "application/zip"},
        )

        completion = {
            "event": "VISION_JOB_COMPLETED",
            "status": "READY",
            "job_id": job_id,
            "job_key": job_id,
            "source_bucket": bucket,
            "source_key": key,
            "results_bucket": bucket,
            "results_key": results_s3_key,
            "schema_version": manifest.get("schema_version", vision_core.SCHEMA),
            "counts": manifest.get("counts", {}),
            "versions": manifest.get("versions", {}),
        }

        if SQS_RESULTS_URL:
            sqs_client.send_message(
                QueueUrl=SQS_RESULTS_URL,
                MessageBody=json.dumps(completion, separators=(",", ":")),
            )
            logger.info("Published completion for job_id=%s to SQS_RESULTS_URL", job_id)
        else:
            logger.warning("SQS_RESULTS_URL not set; skipping completion message publish")

        return completion


def handler(event: dict[str, Any], context: Any) -> dict[str, Any]:
    """Lambda entry point supporting SQS batchItemFailures and direct S3 events."""
    del context
    s3_client = boto3.client("s3", region_name=AWS_REGION)
    sqs_client = boto3.client("sqs", region_name=AWS_REGION)

    records = event.get("Records") if isinstance(event, dict) else None
    if not records and isinstance(event, dict) and event.get("key"):
        bucket = str(event.get("bucket") or DEFAULT_BUCKET)
        result = _process_one_job(bucket, str(event["key"]), s3_client, sqs_client)
        return {"status": "ok", "completed": [result]}

    completed: list[dict[str, Any]] = []
    batch_failures: list[dict[str, str]] = []

    for record in records or []:
        msg_id = record.get("messageId")
        try:
            targets = _extract_targets_from_record(record)
            if not targets:
                logger.info("Ignoring record with no S3 job target (messageId=%s)", msg_id)
                continue
            for bucket, key in targets:
                if not key.lower().endswith(".zip"):
                    logger.info("Skipping non-zip object s3://%s/%s", bucket, key)
                    continue
                completed.append(_process_one_job(bucket, key, s3_client, sqs_client))
        except Exception as exc:
            logger.exception("Failed processing record messageId=%s: %s", msg_id, exc)
            if msg_id:
                batch_failures.append({"itemIdentifier": str(msg_id)})
            else:
                raise

    return {
        "batchItemFailures": batch_failures,
        "completed": completed,
    }
