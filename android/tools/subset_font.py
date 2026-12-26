"""从 Noto Serif SC（OFL 1.1）裁出界面用字。改了界面文案后重跑：
python tools/subset_font.py C:/Windows/Fonts/NotoSerifSC-VF.ttf   （需要 pip 包 fonttools）"""
import pathlib, sys
from fontTools import subset
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont

root = pathlib.Path(__file__).resolve().parent.parent / "app/src/main"
text = "".join(p.read_text(encoding="utf-8") for p in (root / "kotlin/com/modu/lansync/ui").glob("*.kt"))
chars = {ord(c) for c in text if ord(c) >= 0x3000} | set(range(0x20, 0x7F))
font = instantiateVariableFont(TTFont(sys.argv[1]), {"wght": 500})
opt = subset.Options(layout_features=["*"], name_IDs=["*"], notdef_outline=True)
s = subset.Subsetter(opt)
s.populate(unicodes=chars)
s.subset(font)
out = root / "res/font/modu_serif.ttf"
font.save(out)
print(len(chars), "字", out.stat().st_size // 1024, "KB")
