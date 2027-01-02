C=/home/runner/work/ciacola/ciacola/app/ciacola; d=$(find ~/.local/share/ciacola/documents -name tc.deck.json | head -1); echo "deck $d"
echo "== wait"; line=$($C review-wait --deck=$d --timeout=90s); echo "$line"; echo "-- exit $?"
id=$(echo "$line" | grep '| slide=' | head -1 | cut -d' ' -f1); echo "id: $id"; ls -l "$(echo "$line" | grep '| slide=' | head -1 | sed 's/.*capture=//')"
sed -i 's/41 s/42 s/' $d
echo "== lint"; $C lint --deck=$d
echo "== resolve"; $C review-resolve $id --deck=$d --resolution="Changed it at the café"; echo "-- exit $?"
echo "== export"; $C review-export --deck=$d --include-taken --json
echo "== wait again"; $C review-wait --deck=$d --timeout=3s; echo "-- exit $?"; echo AGENTDONE
