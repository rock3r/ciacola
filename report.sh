echo "#### $1"
echo "#### $1 screen saver of the X server: $(xssstate -s)"
ask() { echo "#### $1: $(gdbus call --session --dest $2 --object-path $3 --method $4 $5 2>&1 | cut -c1-200)"; }
ask "$1 GNOME session, inhibited" org.gnome.SessionManager /org/gnome/SessionManager org.gnome.SessionManager.IsInhibited 12
ask "$1 Xfce power manager, inhibited" org.freedesktop.PowerManagement /org/freedesktop/PowerManagement/Inhibit org.freedesktop.PowerManagement.Inhibit.HasInhibit
ask "$1 names" org.freedesktop.DBus /org/freedesktop/DBus org.freedesktop.DBus.NameHasOwner org.freedesktop.ScreenSaver
