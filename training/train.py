"""Обучение сегментации чеков на синтетических кадрах. Python 3.12."""
import argparse
import time
from pathlib import Path

import cv2 as cv
import numpy as np
import torch
from torch import nn
from torch.nn import functional as F

SIDE = 160
MODEL = Path(__file__).resolve().parents[1] / "app/src/main/resources/dev/vlad/receipts/receipt.onnx"
Y, X = np.mgrid[-1:1:complex(SIDE), -1:1:complex(SIDE)].astype(np.float32)
cv.setNumThreads(1)


def flat_scene(rng):
    # Снимки без наклона, с ровным фоном, резкими краями и разным шагом печати.
    u = rng.uniform
    n = rng.integers
    h, w = int(n(320, 1000)), int(n(320, 1000))
    table = u(25, 201)
    image = np.full((h, w), table, np.uint8)
    mask = np.zeros_like(image)
    width = int(w * u(.065, .54))
    height = int(h * u(.08, .68))
    x, y = int(n(2, w - width - 2)), int(n(2, h - height - 2))
    paper = image[y:y+height, x:x+width]
    white = int(u(max(table + 10, 168), 255))
    paper.fill(white)
    if rng.random() < .8:
        mask[y:y+height, x:x+width] = 1
        ink = int(u(15, white - 20))
        pitch = int(n(7, max(8, min(30, height // 3))))
        step = int(n(4, 12))
        style = n(3)
        for row in range(height // 11, height * 10 // 11, pitch):
            if style == 0:
                cv.putText(paper, "TEST 45.00", (width // 12, row + pitch // 2),
                           cv.FONT_HERSHEY_SIMPLEX, pitch / 38, ink, 1, cv.LINE_AA)
            else:
                end = width * 9 // 10 if style == 1 else int(n(width // 3, width))
                for col in range(width // 10, end, step):
                    paper[row:row+pitch*2//5, col:col+step//2] = ink
    image = cv.resize(image, (SIDE, SIDE), interpolation=cv.INTER_AREA)
    mask = cv.resize(mask, (SIDE, SIDE), interpolation=cv.INTER_AREA)
    if n(2):
        image = cv.GaussianBlur(image, (7, 7), u(.3, 1.2))
    if n(2):
        image = (image + rng.normal(0, u(.3, 5), image.shape)).clip(0, 255).astype(np.uint8)
    return (image, mask) if n(2) else (image.T, mask.T)


def scene(rng):
    u = rng.uniform
    n = rng.integers
    size = (SIDE, SIDE)
    table = u(20, 210)
    image = cv.resize(rng.standard_normal((n(2, 14), n(2, 14)), dtype=np.float32), size)
    image = table + image * u(0, 15)
    if rng.random() < .72:
        # Волокна дерева, ткань, полосы.
        grain = cv.resize(rng.standard_normal((SIDE, n(1, 7)), dtype=np.float32), size)
        image += (grain if n(2) else grain.T) * u(2, 18)
    for _ in range(n(4)):
        x, y = n(-40, SIDE, 2).tolist()
        color = float(u(15, 244))
        if n(2):
            cv.rectangle(image, (x, y), (x + int(n(8, 92)), y + int(n(8, 95))), color, -1)
        else:
            cv.circle(image, (x, y), int(n(4, 45)), color, -1)

    mask = np.zeros(size, np.uint8)
    kind = rng.random()
    if kind > .12:
        # Короткие, узкие, частично выходящие за кадр и пустые листы.
        span = u(11, 58) if rng.random() < .55 else u(58, 173)
        width = span * u(.28 if span > 40 else .55, 1)
        angle = 90 * int(n(4)) + rng.normal(0, 11 if n(2) else 1)
        center = 80 + rng.normal(0, 20, 2)
        pts = cv.boxPoints((tuple(center), (width, span), angle))
        pts += rng.normal(0, .035 * width, pts.shape).astype(np.float32)
        height = int(96 * span / width)
        white = u(max(164, table + 7), 255)
        paper = np.full((height, 96), white, np.float32)
        if kind > .24:
            pitch = int(n(8, 22))
            ink = float(u(10, white - 42))
            for y in range(int(n(5, 18)), height - pitch, pitch):
                end = int(n(29, 90))
                line = paper[y:y + int(n(4, pitch)), 7:end]
                line[rng.random(line.shape) < .43] = ink
                if end < 68 and n(2):
                    line = paper[y:y+6, 73:90]
                    line[rng.random(line.shape) < .46] = ink
            if rng.random() < .4:
                paper[-29:-10, 14:82] = rng.choice([white, ink], size=68)
        transform = cv.getPerspectiveTransform(
            np.float32([[0, height], [0, 0], [96, 0], [96, height]]), pts)
        # Сглаживание мелкой печати при уменьшении.
        smooth = cv.GaussianBlur(paper, (0, 0), max(.35, 29 / width))
        warped = cv.warpPerspective(smooth, transform, size, borderMode=cv.BORDER_REPLICATE)
        cv.fillConvexPoly(mask, np.rint(pts).astype(np.int32), 1)
        if n(2):
            shadow = cv.GaussianBlur(np.roll(mask.astype(np.float32), (3, 2), (0, 1)), (9, 9), 2)
            image *= 1 - u(.08, .35) * shadow
        image = np.where(mask, warped, image)
        if kind <= .24:
            mask.fill(0)
    image += X * u(-26, 26) + Y * u(-26, 26)
    if n(2):
        r2 = (X - u(-.7, .7)) ** 2 + (Y - u(-.7, .7)) ** 2
        image += u(-42, 105) * np.exp(-r2 * u(1, 9))
    image = cv.GaussianBlur(image, (9, 9), u(.18, 1.65) if n(2) else .35)
    image += rng.standard_normal(size, dtype=np.float32) * u(.3, 6)
    return image.clip(0, 255).astype(np.uint8), mask


def block(a, b, step=1):
    return nn.Sequential(nn.Conv2d(a, b, 3, step, 1, bias=False), nn.BatchNorm2d(b), nn.ReLU())


class Segmenter(nn.Module):
    def __init__(self):
        super().__init__()
        self.a = nn.Sequential(block(1, 8, 2), block(8, 8))
        self.b = nn.Sequential(block(8, 16, 2), block(16, 16))
        self.c = nn.Sequential(block(16, 24, 2), block(24, 24))
        self.d = nn.Sequential(block(24, 32, 2), block(32, 32), block(32, 32))
        self.up_c = block(56, 24)
        self.up_b = block(40, 16)
        self.out = nn.Sequential(block(24, 8), nn.Conv2d(8, 1, 1))

    def forward(self, x):
        def join(a, b):
            return torch.cat((a, F.interpolate(b, scale_factor=2)), 1)
        a = self.a(x)
        b = self.b(a)
        c = self.c(b)
        d = self.up_c(join(c, self.d(c)))
        e = self.up_b(join(b, d))
        return self.out(join(a, e))


def batch(rng, count, device):
    frames, masks = zip(*(flat_scene(rng) if rng.random() < .27 else scene(rng) for _ in range(count)))
    x = torch.from_numpy(np.stack(frames)).unsqueeze(1).to(device).float()
    y = torch.from_numpy(np.stack(masks)).unsqueeze(1).to(device).float()
    return x / 127.5 - 1, F.avg_pool2d(y, 2)


def train(steps, device):
    torch.manual_seed(73)
    rng = np.random.default_rng(42)
    model = Segmenter().to(device)
    optimizer = torch.optim.AdamW(model.parameters(), lr=.003)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, steps, eta_min=.00012)
    start = time.monotonic()
    for i in range(1, steps + 1):
        x, y = batch(rng, 24, device)
        logits = model(x)
        prob = logits.sigmoid()
        axes = (2, 3)
        dice = (2 * (prob * y).sum(axes) + 1) / ((prob + y).sum(axes) + 1)
        loss = F.binary_cross_entropy_with_logits(logits, y) + .4 * (1 - dice.mean())
        optimizer.zero_grad(set_to_none=True)
        loss.backward()
        optimizer.step()
        scheduler.step()
        if i in (1, 20) or i % 100 == 0:
            print(i, "loss", round(loss.item(), 4), "seconds", round(time.monotonic()-start, 1), flush=True)
    model = nn.Sequential(model.cpu().eval(), nn.Sigmoid())
    torch.onnx.export(model, torch.zeros(1, 1, SIDE, SIDE), str(MODEL), opset_version=13)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--steps", type=int, default=4000)
    parser.add_argument("--device", default="cpu")
    args = parser.parse_args()
    torch.set_num_threads(4)
    train(args.steps, args.device)
