#!/bin/bash
#
# Installeert of werkt SteVe bij vanuit deze checkout en zet het op als
# systemd-service, zodat het automatisch start na een herstart of stroomuitval.
#
# Gebruik (als gewone gebruiker, NIET als root):
#   git clone -b production https://github.com/fluppie/steve steve-new
#   cd steve-new
#   bash deploy/install.sh
#
# Wat het doet:
#   1. Java 25 installeren als dat ontbreekt
#   2. de oude SteVe stoppen
#   3. een back-up van de database maken
#   4. de instellingen uit de oude installatie overnemen
#   5. bouwen (dit migreert ook de database naar de nieuwe versie)
#   6. de systemd-service 'steve' installeren, aanzetten en starten
#
# De oude installatie (standaard ~/steve) blijft onaangeroerd staan.
# Andere oude map?  OLD_DIR=/pad/naar/oude/steve bash deploy/install.sh
#
# Draait deze commit al, dan vraagt het script eerst of er toch opnieuw gebouwd moet worden.
# Het waarschuwt ook als GitHub nieuwere commits heeft die nog niet binnengehaald zijn.
# Zonder vragen opnieuw bouwen: REBUILD=1 bash deploy/install.sh
#
set -euo pipefail

SERVICE="steve"
REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OLD_DIR="${OLD_DIR:-$HOME/steve}"
BACKUP_DIR="${BACKUP_DIR:-$HOME/steve-backups}"
NEW_CONF="$REPO_DIR/src/main/resources/application-prod.properties"
STAMP="$(date +%Y%m%d-%H%M%S)"

step() { printf '\n=== %s\n' "$*"; }
die()  { printf '\nFOUT: %s\n' "$*" >&2; exit 1; }

# Waarde van een sleutel uit een .properties-bestand ("sleutel = waarde").
prop() {
    awk -v k="$1" '
        /^[ \t]*[#!]/ { next }
        {
            i = index($0, "="); if (i == 0) next
            key = substr($0, 1, i - 1); gsub(/^[ \t]+|[ \t]+$/, "", key)
            if (key == k) {
                val = substr($0, i + 1); gsub(/^[ \t]+|[ \t]+$/, "", val)
                print val; exit
            }
        }' "$2"
}

[ "$(id -u)" -ne 0 ] || die "Draai dit script als gewone gebruiker, niet als root (SteVe mag niet als root draaien)."
[ -f "$REPO_DIR/pom.xml" ] || die "Geen pom.xml in $REPO_DIR; draai het script vanuit de SteVe-checkout."
[ "$REPO_DIR" != "$(cd "$OLD_DIR" 2>/dev/null && pwd)" ] || die "De nieuwe checkout mag niet dezelfde map zijn als de oude installatie ($OLD_DIR)."

# --- 0. Is er wel iets nieuws? --------------------------------------------
# Na een geslaagde installatie bewaren we welke commit draait. Is de checkout daarna niet veranderd,
# dan vragen we eerst of er toch opnieuw gebouwd moet worden (stoppen, back-up en bouwen kosten
# minuten en een onderbreking voor de laadpalen). Zonder vraag opnieuw bouwen: REBUILD=1
STATE_FILE="${STATE_FILE:-$HOME/.config/steve-install/installed-commit}"
CUR_COMMIT="$(git -C "$REPO_DIR" rev-parse HEAD 2>/dev/null || echo onbekend)"
CUR_BRANCH="$(git -C "$REPO_DIR" rev-parse --abbrev-ref HEAD 2>/dev/null || echo onbekend)"
echo "Checkout          : $CUR_BRANCH, commit $(git -C "$REPO_DIR" log -1 --format='%h %s' 2>/dev/null || echo "$CUR_COMMIT")"

ask_yes() { # $1 = vraag; REBUILD=1 beantwoordt met ja, geen terminal = nee
    local a="${REBUILD:-}"
    [ -n "$a" ] || read -r -p "$1 [j/N] " a || a=""
    case "$a" in j|J|ja|Ja|1|y|Y) return 0 ;; *) return 1 ;; esac
}

# Staan er op GitHub nieuwere commits die nog niet binnengehaald zijn?
if git -C "$REPO_DIR" fetch -q 2>/dev/null; then
    BEHIND="$(git -C "$REPO_DIR" rev-list --count 'HEAD..@{u}' 2>/dev/null || echo 0)"
    if [ "${BEHIND:-0}" -gt 0 ]; then
        echo
        echo "LET OP: op GitHub staan $BEHIND nieuwere commit(s) op $CUR_BRANCH die hier nog niet staan:"
        git -C "$REPO_DIR" log --format='  %h %s' 'HEAD..@{u}' | head -n 10
        echo "Haal ze eerst binnen met:  git pull && bash deploy/install.sh"
        ask_yes "Toch verder met de huidige (oudere) versie?" || { echo "Gestopt; er is niets gewijzigd."; exit 0; }
    fi
else
    echo "(GitHub niet bereikbaar; niet gecontroleerd of er nieuwere commits zijn.)"
fi

# Lokale wijzigingen aan gevolgde bestanden tellen als "nieuw". De instellingen (skip-worktree) en de
# keystore (genegeerd) tellen niet mee.
DIRTY="$(git -C "$REPO_DIR" status --porcelain --untracked-files=no 2>/dev/null || true)"
LAST_COMMIT="$(cat "$STATE_FILE" 2>/dev/null || true)"
if [ -n "$LAST_COMMIT" ] && [ "$LAST_COMMIT" = "$CUR_COMMIT" ] && [ -z "$DIRTY" ] \
    && systemctl is-active --quiet "$SERVICE" 2>/dev/null; then
    echo
    echo "Geen wijzigingen: deze commit draait al (geinstalleerd op $(date -r "$STATE_FILE" '+%d-%m-%Y %H:%M'))."
    ask_yes "Toch opnieuw bouwen en installeren?" || { echo "Niets gedaan; SteVe draait gewoon verder."; exit 0; }
fi

# --- Oude configuratie zoeken -------------------------------------------
OLD_CONF=""
for f in "$OLD_DIR/src/main/resources/application-prod.properties" \
         "$OLD_DIR/src/main/resources/config/prod/main.properties"; do
    [ -f "$f" ] && { OLD_CONF="$f"; break; }
done
[ -n "$OLD_CONF" ] || die "Geen oude configuratie gevonden onder $OLD_DIR. Geef de juiste map op met OLD_DIR=..."
echo "Oude configuratie : $OLD_CONF"
echo "Nieuwe installatie: $REPO_DIR"

step "sudo-rechten vragen"
sudo -v
# sudo geldig houden tijdens de (lange) build.
( while sleep 60; do sudo -n true 2>/dev/null || exit; done ) &
KEEPALIVE=$!
CNF=""
cleanup() { kill "$KEEPALIVE" 2>/dev/null || true; [ -z "$CNF" ] || rm -f "$CNF"; }
trap cleanup EXIT

command -v curl >/dev/null && command -v git >/dev/null \
    || { sudo apt-get update; sudo apt-get install -y curl git; }

# --- 1. Java 25 ----------------------------------------------------------
step "Java 25 controleren"
find_java25() { ls -d /usr/lib/jvm/java-25-openjdk-* 2>/dev/null | head -n 1; }
JAVA_HOME_25="$(find_java25 || true)"
if [ -z "$JAVA_HOME_25" ]; then
    echo "Java 25 niet gevonden, wordt geinstalleerd..."
    sudo apt-get update
    sudo apt-get install -y openjdk-25-jdk-headless \
        || die "openjdk-25-jdk-headless kon niet geinstalleerd worden. Installeer Java 25 handmatig en start opnieuw."
    JAVA_HOME_25="$(find_java25 || true)"
fi
[ -x "$JAVA_HOME_25/bin/javac" ] || die "Geen volledige JDK 25 gevonden in /usr/lib/jvm (javac ontbreekt)."
export JAVA_HOME="$JAVA_HOME_25"
"$JAVA_HOME/bin/java" -version 2>&1 | head -n 1

# --- 2. Oude SteVe stoppen ----------------------------------------------
step "Draaiende SteVe stoppen"
if systemctl is-active --quiet "$SERVICE" 2>/dev/null; then
    sudo systemctl stop "$SERVICE"
fi
if pgrep -u "$(id -u)" -f 'java .*steve\.(jar|war)' >/dev/null; then
    pkill -u "$(id -u)" -f 'java .*steve\.(jar|war)' || true
    for _ in $(seq 1 30); do
        pgrep -u "$(id -u)" -f 'java .*steve\.(jar|war)' >/dev/null || break
        sleep 1
    done
    pgrep -u "$(id -u)" -f 'java .*steve\.(jar|war)' >/dev/null \
        && die "De oude SteVe stopt niet. Stop hem handmatig (CTRL+C in zijn venster) en start dit script opnieuw."
fi
echo "Geen SteVe meer actief."

# --- 3. Database-back-up -------------------------------------------------
step "Back-up van de database"
DB_IP="$(prop db.ip "$OLD_CONF")"; DB_PORT="$(prop db.port "$OLD_CONF")"
DB_SCHEMA="$(prop db.schema "$OLD_CONF")"; DB_USER="$(prop db.user "$OLD_CONF")"
DB_PASS="$(prop db.password "$OLD_CONF")"
[ -n "$DB_SCHEMA" ] && [ -n "$DB_USER" ] || die "db.schema of db.user ontbreekt in $OLD_CONF."

DUMP_BIN="$(command -v mariadb-dump || command -v mysqldump || true)"
[ -n "$DUMP_BIN" ] || die "mysqldump/mariadb-dump niet gevonden; zonder back-up ga ik niet verder."

mkdir -p "$BACKUP_DIR"; chmod 700 "$BACKUP_DIR"
CNF="$(mktemp)"; chmod 600 "$CNF"
printf '[client]\nhost=%s\nport=%s\nuser=%s\npassword="%s"\n' \
    "${DB_IP:-localhost}" "${DB_PORT:-3306}" "$DB_USER" "$DB_PASS" > "$CNF"

DUMP="$BACKUP_DIR/$DB_SCHEMA-$STAMP.sql.gz"
dump() { "$DUMP_BIN" --defaults-extra-file="$CNF" --single-transaction --no-tablespaces "$@" "$DB_SCHEMA" 2>/dev/null | gzip > "$DUMP"; }
dump --routines || dump --routines --protocol=TCP || dump || dump --protocol=TCP \
    || { rm -f "$DUMP"; die "De databaseback-up is mislukt (draait de database? klopt db.user/db.password?); er is niets gewijzigd."; }
[ "$(gzip -dc "$DUMP" | head -c 2000 | wc -c)" -gt 500 ] || die "De databaseback-up lijkt leeg ($DUMP); er is niets gewijzigd."
echo "Back-up: $DUMP ($(du -h "$DUMP" | cut -f1))"

# Welke database draait er: MariaDB of MySQL?
CLIENT_BIN="$(command -v mariadb || command -v mysql || true)"
DB_KIND="mysql"
if [ -n "$CLIENT_BIN" ] && "$CLIENT_BIN" --defaults-extra-file="$CNF" -N -e 'select version()' 2>/dev/null | grep -qi mariadb; then
    DB_KIND="mariadb"
fi
echo "Databasetype: $DB_KIND"

# --- 3b. Controle: OCPP-tags die aan meerdere gebruikers hangen ----------
# Vanaf databaseversie 1.0.8 mag een OCPP-tag nog maar bij EEN gebruiker horen.
# Staat dezelfde tag bij meerdere gebruikers, dan mislukt de migratie.
sql() {
    "$CLIENT_BIN" --defaults-extra-file="$CNF" "$@" "$DB_SCHEMA" 2>/dev/null \
        || "$CLIENT_BIN" --defaults-extra-file="$CNF" --protocol=TCP "$@" "$DB_SCHEMA"
}
if [ -n "$CLIENT_BIN" ]; then
    OLD_COLUMN="$(sql -N -e "select count(*) from information_schema.columns where table_schema = database() and table_name = 'user' and column_name = 'ocpp_tag_pk'")"
    if [ "$OLD_COLUMN" = "1" ]; then
        step "Controle op OCPP-tags die bij meerdere gebruikers staan"
        # Resten van een eerder mislukte migratie opruimen (alleen als de tabel leeg is).
        if [ "$(sql -N -e "select count(*) from information_schema.tables where table_schema = database() and table_name = 'user_ocpp_tag'")" = "1" ]; then
            [ "$(sql -N -e 'select count(*) from user_ocpp_tag')" = "0" ] \
                || die "Tabel user_ocpp_tag bestaat al en is niet leeg; dit moet handmatig bekeken worden."
            sql -e 'drop table user_ocpp_tag'
            echo "Lege tabel user_ocpp_tag van de vorige poging verwijderd."
        fi
        sql -e 'delete from schema_version where success = 0'

        DUP_WHERE='ocpp_tag_pk in (select ocpp_tag_pk from (select ocpp_tag_pk from user where ocpp_tag_pk is not null group by ocpp_tag_pk having count(*) > 1) d)'
        DUPS="$(sql -N -e "select count(*) from user where $DUP_WHERE")"
        if [ "$DUPS" != "0" ]; then
            echo "Deze OCPP-tags staan bij meer dan een gebruiker:"
            sql -t -e "select o.id_tag as tag, u.user_pk as gebruiker_nr, u.first_name as voornaam, u.last_name as naam from user u join ocpp_tag o on o.ocpp_tag_pk = u.ocpp_tag_pk where u.$DUP_WHERE order by o.id_tag, u.user_pk"
            echo
            echo "Oplossing: per tag blijft de koppeling bij de gebruiker met het LAAGSTE nummer"
            echo "(de oudste); bij de andere gebruikers wordt alleen de koppeling losgemaakt."
            echo "De tags zelf en de gebruikers blijven bestaan, laden blijft werken."
            ANSWER="${FIX_TAGS:-}"
            [ -n "$ANSWER" ] || read -r -p "Zo oplossen? [j/N] " ANSWER
            case "$ANSWER" in
                j|J|ja|Ja|1|y|Y) ;;
                *) die "Gestopt; aan je gegevens is niets gewijzigd. Pas de koppelingen eerst zelf aan (oude SteVe: Data Management > Users) en start dit script opnieuw." ;;
            esac
            sql -e "update user u join (select ocpp_tag_pk, min(user_pk) as keep_pk from user where ocpp_tag_pk is not null group by ocpp_tag_pk having count(*) > 1) d on d.ocpp_tag_pk = u.ocpp_tag_pk set u.ocpp_tag_pk = null where u.user_pk <> d.keep_pk"
            [ "$(sql -N -e "select count(*) from user where $DUP_WHERE")" = "0" ] || die "Er staan nog steeds dubbele koppelingen."
            echo "Dubbele koppelingen losgemaakt."
        else
            echo "Geen dubbele koppelingen."
        fi
    fi
fi

# --- 4. Instellingen overnemen -------------------------------------------
step "Instellingen overnemen uit de oude installatie"
git -C "$REPO_DIR" update-index --no-skip-worktree "src/main/resources/application-prod.properties" 2>/dev/null || true
git -C "$REPO_DIR" checkout -- "src/main/resources/application-prod.properties"
TMP_CONF="$(mktemp)"; chmod 600 "$TMP_CONF"
awk '
    function trim(s) { gsub(/^[ \t]+|[ \t]+$/, "", s); return s }
    FNR == NR {
        if ($0 ~ /^[ \t]*[#!]/) next
        i = index($0, "="); if (i == 0) next
        old[trim(substr($0, 1, i - 1))] = trim(substr($0, i + 1))
        next
    }
    {
        i = index($0, "=")
        if ($0 !~ /^[ \t]*[#!]/ && i > 0) {
            k = trim(substr($0, 1, i - 1))
            if ((k in old) && k != "profile" && k != "db.sql.logging" && k != "steve.version" && k != "git.describe") {
                print k " =" (old[k] == "" ? "" : " " old[k]); n++; next
            }
        }
        print
    }
    END { print n " instellingen overgenomen" > "/dev/stderr" }
' "$OLD_CONF" "$NEW_CONF" > "$TMP_CONF"
cat "$TMP_CONF" > "$NEW_CONF"; rm -f "$TMP_CONF"
chmod 600 "$NEW_CONF"
# Het bestand bevat wachtwoorden: nooit per ongeluk meecommitten.
git -C "$REPO_DIR" update-index --skip-worktree "src/main/resources/application-prod.properties"

# Vanaf SteVe 3.9 is er nog maar EEN poort (http.port): met https.enabled = true
# spreekt die poort alleen nog https/wss en werken ws://-laadpalen niet meer.
# Standaard zetten we https daarom uit. Behouden: KEEP_HTTPS=1 bash deploy/install.sh
SCHEME="http"
if [ "$(prop https.enabled "$NEW_CONF")" = "true" ]; then
    if [ "${KEEP_HTTPS:-0}" = "1" ]; then
        SCHEME="https"
        echo "LET OP: https blijft aan; poort $(prop http.port "$NEW_CONF") spreekt nu ALLEEN https/wss."
    else
        sed -i 's/^https\.enabled[ \t]*=.*/https.enabled = false/' "$NEW_CONF"
        echo "LET OP: https is uitgezet. Deze versie heeft maar een poort; poort $(prop https.port "$NEW_CONF") (https) vervalt,"
        echo "        alles loopt over http/ws op poort $(prop http.port "$NEW_CONF")."
    fi
fi

KEYSTORE="$(prop keystore.path "$NEW_CONF")"
if [ -n "$KEYSTORE" ] && [ ! -f "$KEYSTORE" ] && [ ! -f "$REPO_DIR/$KEYSTORE" ]; then
    if [ -f "$OLD_DIR/$KEYSTORE" ]; then
        mkdir -p "$(dirname "$REPO_DIR/$KEYSTORE")"
        cp -p "$OLD_DIR/$KEYSTORE" "$REPO_DIR/$KEYSTORE"
        echo "Keystore gekopieerd: $KEYSTORE"
    else
        echo "LET OP: keystore '$KEYSTORE' niet gevonden; https start mogelijk niet."
    fi
fi

# --- 5. Bouwen (migreert ook de database) --------------------------------
step "SteVe bouwen (profiel prod,$DB_KIND) - dit duurt enkele minuten"
cd "$REPO_DIR"
./mvnw -B -ntp clean package -Pprod,"$DB_KIND" \
    || die "De build is mislukt. De oude installatie in $OLD_DIR staat er nog; de database kan al gemigreerd zijn. Terugzetten: gzip -dc $DUMP | mysql -u $DB_USER -p $DB_SCHEMA"
[ -f "$REPO_DIR/target/steve.war" ] || die "target/steve.war is niet aangemaakt."

# --- 6. systemd-service --------------------------------------------------
step "systemd-service '$SERVICE' installeren"
UNIT_TMP="$(mktemp)"
sed -e "s|@USER@|$(id -un)|g" \
    -e "s|@DIR@|$REPO_DIR|g" \
    -e "s|@JAVA@|$JAVA_HOME/bin/java|g" \
    "$REPO_DIR/deploy/steve.service" > "$UNIT_TMP"
sudo install -m 644 -o root -g root "$UNIT_TMP" "/etc/systemd/system/$SERVICE.service"
rm -f "$UNIT_TMP"
sudo systemctl daemon-reload
sudo systemctl enable "$SERVICE"
sudo systemctl restart "$SERVICE"

step "Wachten tot SteVe antwoordt"
HOST="$(prop server.host "$NEW_CONF")"; PORT="$(prop http.port "$NEW_CONF")"
CTX="$(prop context.path "$NEW_CONF")"
URL="$SCHEME://${HOST:-127.0.0.1}:${PORT:-8080}/${CTX:+$CTX/}manager/signin"
OK=""
for _ in $(seq 1 60); do
    if curl -k -s -o /dev/null --max-time 3 "$URL"; then OK=1; break; fi
    sleep 3
done
if [ -z "$OK" ]; then
    sudo journalctl -u "$SERVICE" -n 40 --no-pager || true
    die "SteVe antwoordt niet op $URL. Zie de regels hierboven en ~/logs/steve.log."
fi

# Onthouden welke commit nu draait (voor "Is er wel iets nieuws?" de volgende keer).
# Met lokale wijzigingen niet: dan wordt de volgende keer altijd opnieuw gebouwd.
if [ -z "$DIRTY" ] && [ "$CUR_COMMIT" != "onbekend" ]; then
    mkdir -p "$(dirname "$STATE_FILE")"
    echo "$CUR_COMMIT" > "$STATE_FILE"
else
    rm -f "$STATE_FILE"
fi

cat <<EOF

KLAAR. SteVe draait als service en start automatisch bij het opstarten.
  Webpagina : $SCHEME://${HOST:-127.0.0.1}:${PORT:-8080}/${CTX:+$CTX/}manager/home
  Status    : systemctl status $SERVICE
  Herstarten: sudo systemctl restart $SERVICE
  Logboek   : journalctl -u $SERVICE -f   (en ~/logs/steve.log)
  Back-up   : $DUMP
  Oude versie staat nog in $OLD_DIR (niet meer handmatig starten).
EOF
