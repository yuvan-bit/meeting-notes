"""Generate an entirely synthetic chat task table for the offline OCR regression."""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

root = Path(__file__).resolve().parents[1]
font = ImageFont.truetype("C:/Windows/Fonts/msyh.ttc", 34)
image = Image.new("RGB", (1200, 360), "white")
draw = ImageDraw.Draw(image)
for x in (8, 120, 330, 1190):
    draw.line((x, 8, x, 350), fill=(120, 120, 120), width=2)
for y in (8, 90, 175, 260, 350):
    draw.line((8, y, 1190, y), fill=(120, 120, 120), width=2)
rows = [("序号", "姓名", "任务要求"), ("1", "小茗", "明天提交实验报告"),
        ("2", "王甲", "上传课堂作业"), ("3", "李乙", "已经完成")]
for y, row in zip((25, 108, 193, 278), rows):
    for x, text in zip((25, 160, 370), row):
        draw.text((x, y), text, font=font, fill="black")
path = root / "tests/fixtures/chat-task-table.png"
path.parent.mkdir(parents=True, exist_ok=True)
image.save(path)
