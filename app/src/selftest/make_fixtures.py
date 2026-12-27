"""Writes the test documents in assets/selftest. Needs reportlab and pikepdf: python3 make_fixtures.py assets/selftest"""
import sys,io,os,zipfile
from reportlab.pdfgen import canvas
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.cidfonts import CIDFont, UnicodeCIDFont, findCMapFile
from reportlab.pdfbase.ttfonts import TTFont
import pikepdf
out=sys.argv[1]
def pdf(name,draw,**k):
    c=canvas.Canvas(os.path.join(out,name),invariant=1,**k); draw(c); c.save()
def plain(c):
    c.setFont('Helvetica',12); c.drawString(72,720,'The blue heron lands at dawn.'); c.showPage()
    c.setFont('Times-Roman',12); c.drawString(72,720,'Second page about copper kettles.'); c.showPage()
pdf('plain.pdf',plain)
def cjk(c):
    y=720
    for f,t in (('STSong-Light','北京的秋天很美'),('MSung-Light','臺灣的夜市很熱鬧'),('HeiseiMin-W3','東京の春は美しい'),('HYSMyeongJo-Medium','서울의 가을 하늘')):
        pdfmetrics.registerFont(UnicodeCIDFont(f)); c.setFont(f,14); c.drawString(72,y,t); y-=30
    c.showPage()
pdf('cjk.pdf',cjk)
# reportlab names the Simplified Chinese encoding for its Traditional Chinese font, which no reader can make sense of.
cjk_path=os.path.join(out,'cjk.pdf')
with pikepdf.open(cjk_path,allow_overwriting_input=True) as p:
    for font in p.pages[0].Resources.Font.values():
        if '/DescendantFonts' in font and str(font.DescendantFonts[0].CIDSystemInfo.Ordering)=='CNS1': font.Encoding=pikepdf.Name('/UniCNS-UCS2-H')
    p.save(cjk_path,deterministic_id=True)
def ttf(c):
    pdfmetrics.registerFont(TTFont('DV','/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf')); c.setFont('DV',12); c.drawString(72,720,'Привет, Ωmega и naïve café'); c.showPage()
pdf('embedded-font.pdf',ttf)
p=pikepdf.open(os.path.join(out,'plain.pdf'))
p.save(os.path.join(out,'owner-locked.pdf'),encryption=pikepdf.Encryption(owner='owner-secret',user='',R=6,allow=pikepdf.Permissions(modify_other=False)))
p.save(os.path.join(out,'password.pdf'),encryption=pikepdf.Encryption(owner='owner-secret',user='user-secret',R=4))
def empty(c): c.rect(72,72,100,100,fill=1); c.showPage()
pdf('scanned.pdf',empty)
doc='''<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>The green lantern hangs by the door.</w:t></w:r></w:p></w:body></w:document>'''
with zipfile.ZipFile(os.path.join(out,'note.docx'),'w',zipfile.ZIP_DEFLATED) as z:
    i=zipfile.ZipInfo('word/document.xml',(2026,1,1,0,0,0)); z.writestr(i,doc)
