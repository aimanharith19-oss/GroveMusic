#!/bin/bash
# sample songs with covers, videos and photos, so every page has something to show
mkdir -p smp/Music smp/Movies smp/Pictures; cd smp
i=0
for t in "Morning Light|Aria Bloom|Daybreak" "Slow River|Aria Bloom|Daybreak" "Paper Boats|Aria Bloom|Daybreak" "Night Drive|The Lanterns|City Maps" "Glass Towers|The Lanterns|City Maps" "Last Train|The Lanterns|City Maps" "Blue Hour|Milo Tan|Quiet Rooms" "Window Seat|Milo Tan|Quiet Rooms" "Harbour|Nadia Rahman|Tides" "Salt Air|Nadia Rahman|Tides" "Echo Park|Juniper|Fieldnotes" "Wildflowers|Juniper|Fieldnotes" "Zero Gravity|Orbiters|Signals" "Kites|Orbiters|Signals"; do
  IFS='|' read a b c <<< "$t"; i=$((i+1)); h=$(echo "$c" | cksum | cut -c1-6)
  ffmpeg -loglevel error -y -f lavfi -i "gradients=s=600x600:c0=0x$h:c1=0x202020:d=1" -frames:v 1 c.jpg
  ffmpeg -loglevel error -y -f lavfi -i "sine=f=$((200+i*30))" -i c.jpg -t 150 -map 0 -map 1 -c:a libmp3lame -b:a 96k -c:v copy -disposition:v attached_pic -metadata title="$a" -metadata artist="$b" -metadata album="$c" -metadata track=$i -metadata genre="Pop" "Music/$i.mp3"
done
for v in "Harbour Lights S01E01" "Harbour Lights S01E02" "Harbour Lights S01E03" "Harbour Lights S02E01" "Aria Bloom - Morning Light (Official Video)" "The Lanterns - Night Drive MV" "Holiday clip" "Garden tour"; do
  i=$((i+1)); ffmpeg -loglevel error -y -f lavfi -i "gradients=s=640x360:c0=0x$(printf %06x $((i*771233%16777215))):c1=0x101010:speed=0.02" -f lavfi -i "sine=f=300" -t 200 -r 10 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -shortest "Movies/$v.mp4"
done
for n in $(seq 1 18); do ffmpeg -loglevel error -y -f lavfi -i "gradients=s=800x800:c0=0x$(printf %06x $((n*9771233%16777215))):c1=0x$(printf %06x $((n*3371233%16777215)))" -frames:v 1 "Pictures/p$n.jpg"; done
cp Pictures/p1.jpg Pictures/copy.jpg
