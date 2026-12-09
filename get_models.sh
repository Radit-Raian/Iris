#!/bin/sh
# Run once with internet
cd "$(dirname "$0")/app/src/main/assets" 2>/dev/null || { mkdir -p "$(dirname "$0")/app/src/main/assets"; cd "$(dirname "$0")/app/src/main/assets"; }
B=https://storage.googleapis.com/mediapipe-models
wget -O efficientdet_lite0.tflite $B/object_detector/efficientdet_lite0/int8/1/efficientdet_lite0.tflite
wget -O efficientnet_lite0.tflite $B/image_classifier/efficientnet_lite0/float32/1/efficientnet_lite0.tflite
ls -lh
wget -O hand_landmarker.task $B/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task
ls -lh
