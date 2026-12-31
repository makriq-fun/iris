# Third-Party Components in Iris Node

## NCNN (inference engine)
- Upstream: <https://github.com/Tencent/ncnn>
- Pinned release: `20261020`
- License: **BSD-3-Clause**
- Used to build `/opt/iris-node/bin/iris-detector` statically inside `node/Dockerfile`.

## YOLOv8n NCNN weights (optional bundled default model)
- Upstream source model: Ultralytics YOLOv8n (<https://github.com/ultralytics/ultralytics>)
- Converted NCNN assets: <https://github.com/nihui/ncnn-assets> commit `45681cf121a3b12caab69c94f8b0ca336024e054`
  - `yolov8n.ncnn.param` SHA-256: `bb2f26ccdb0981f4e8aed01b531079d3924b877e17ec1bfcfc45e9b7fb4f8d1a`
  - `yolov8n.ncnn.bin` SHA-256: `c7c01d61a7b9b9fe5c5e5300dcc6413777de93083fe4765a2af190d94bc15dcf`
- License: **AGPL-3.0** (inherited from Ultralytics YOLOv8).
- Weights are NOT committed to this Git repository. They are fetched during the Docker build when `DETECTOR_BUNDLE_MODEL=true` (default). To build an image without bundled AGPL weights, pass `--build-arg DETECTOR_BUNDLE_MODEL=false` and supply your own NCNN model via `detection.modelParam` / `detection.modelBin`.
