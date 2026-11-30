# Eigen installatie (branch `production`)

Deze branch volgt een stabiele upstream-release van SteVe en bevat daarnaast
onze eigen aanpassingen en de installatiebestanden in deze map.

## Installeren of bijwerken op een server

```
git clone -b production https://github.com/fluppie/steve steve-new
cd steve-new
bash deploy/install.sh
```

Het script maakt eerst een back-up van de database (in `~/steve-backups`),
neemt de instellingen over uit de oude installatie (`~/steve`), bouwt SteVe en
installeert de systemd-service `steve`, die automatisch start bij het opstarten.

Later bijwerken in dezelfde map (na eigen wijzigingen of een nieuwe versie):

```
cd ~/steve-new
git pull
bash deploy/install.sh
```

Het script stopt de service, maakt een back-up, bouwt opnieuw en start de service.

Maak voor elke update een snapshot van de VM of een databaseback-up: de build
migreert de database en een oudere SteVe werkt daarna niet meer op die database.

## Eén poort

Vanaf SteVe 3.9 is er nog maar één poort (`http.port`). Met `https.enabled = true`
spreekt die poort alleen https/wss. Het installatiescript zet https daarom
standaard uit; met `KEEP_HTTPS=1 bash deploy/install.sh` blijft het aan.

## Wachtwoorden

`src/main/resources/application-prod.properties` bevat op de server de echte
wachtwoorden. Het script markeert dat bestand met `skip-worktree`, zodat het
niet per ongeluk gecommit wordt. Commit het nooit met echte waarden.

## Een nieuwe upstream-release overnemen

```
git remote add upstream https://github.com/steve-community/steve
git fetch upstream --tags
git merge steve-X.Y.Z
```
