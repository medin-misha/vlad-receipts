"""Проверка экспортированной ONNX на новых сценах того же генератора."""
import cv2 as cv
import numpy as np
from train import MODEL, SIDE, flat_scene, scene


def evaluate(generate):
    print(generate.__name__)
    net = cv.dnn.readNetFromONNX(str(MODEL))
    rng = np.random.default_rng(20261217)
    groups = {"small": [], "other": []}
    empty = false = 0
    for _ in range(2000):
        image, mask = generate(rng)
        net.setInput((image.astype(np.float32) / 127.5 - 1)[None, None])
        prob = net.forward()[0, 0]
        truth = cv.resize(mask.astype(np.float32), prob.shape[::-1], interpolation=cv.INTER_AREA) >= .5
        pred = prob >= .5
        if not truth.any():
            empty += 1
            if pred.sum() >= 16:
                false += 1
            continue
        iou = np.logical_and(pred, truth).sum() / np.logical_or(pred, truth).sum()
        groups["small" if mask.sum() <= SIDE * SIDE * .05 else "other"].append(iou)
    for name, scores in groups.items():
        print(name, len(scores), "mean IoU %.4f" % np.mean(scores),
              "IoU >= 0.5", sum(s >= .5 for s in scores))
    print("negative scenes", empty, "predicted >=16 pixels", false)


if __name__ == "__main__":
    evaluate(scene)
    evaluate(flat_scene)
