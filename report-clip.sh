for t in TARGETS text/uri-list x-special/gnome-copied-files UTF8_STRING; do echo "== $t"; timeout 5 xclip -o -selection clipboard -t $t | xxd | head -12; done
