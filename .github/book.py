# small books of our own for the reading test
import subprocess
A=["It had rained since breakfast, and by four o\u2019clock Mrs. Hartley had given up on the washing altogether.","\u201cThere\u2019s no use looking at it like that,\u201d she said. \u201cIt won\u2019t dry any faster.\u201d","Tom pressed his nose to the cold glass. Something was moving, down by the garden gate\u2026 something small, and quick, and very much out of place.","\u201cDon\u2019t turn around,\u201d he whispered. \u201cThere\u2019s somebody out there.\u201d"]
t="Chapter One\n\n"+"\n\n".join(A*8)
open("novel.txt","w").write(t)
open("melayu.txt","w").write("\n\n".join(["Pada suatu petang yang hujan, dia duduk di tepi tingkap dan melihat jalan yang basah itu. Tidak ada sesiapa di luar."]*12))
L=[]
for a in A*4:
    a=a.replace("\u2019","'").replace("\u201c",'"').replace("\u201d",'"').replace("\u2026","..."); w=a.split(); l=""
    for x in w:
        if len(l)+len(x)>70: L.append(l); l=""
        l=(l+" "+x).strip()
    L.append(l)
c="BT /F1 12 Tf 60 780 Td 18 TL "+" ".join("("+l.replace("(","").replace(")","")+") Tj T*" for l in L[:36])+" ET"
o=["<</Type/Catalog/Pages 2 0 R>>","<</Type/Pages/Kids[3 0 R]/Count 1>>","<</Type/Page/Parent 2 0 R/MediaBox[0 0 595 842]/Contents 4 0 R/Resources<</Font<</F1 5 0 R>>>>>>","<</Length %d>>stream\n%s\nendstream"%(len(c),c),"<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>"]
b="%PDF-1.4\n"; at=[]
for i,x in enumerate(o): at.append(len(b)); b+="%d 0 obj%s endobj\n"%(i+1,x)
n=len(b); b+="xref\n0 6\n0000000000 65535 f \n"+"".join("%010d 00000 n \n"%x for x in at)+"trailer<</Size 6/Root 1 0 R>>\nstartxref\n%d\n%%%%EOF"%n
open("novel.pdf","w").write(b)
