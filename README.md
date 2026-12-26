# Swiss Payment Reconciler

**🇫🇷 Français** | [🇬🇧 English](README.en.md)

[![CI](https://github.com/JinyanShao/swiss-payment-reconciler/actions/workflows/ci.yml/badge.svg)](https://github.com/Jinyanshao/swiss-payment-reconciler/actions/workflows/ci.yml)
[![Java](https://img.shields.io/badge/Java-21%20LTS-007396?logo=openjdk&logoColor=white)](https://adoptium.net/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1.3-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-4169E1?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![ISO 20022](https://img.shields.io/badge/ISO%2020022-camt.054%20%2F%20camt.053%20v08-1F2937)](#iso-20022-et-standards-de-paiement-suisses)
[![JaCoCo](https://img.shields.io/badge/Couverture%20lignes-89.6%25-16A34A)](#qualité-et-couverture-de-tests)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

J'ai développé ce service backend Java pour couvrir le cycle complet d'encaissement et de réconciliation bancaire en Suisse : émission de QR-factures conformes aux directives SIX, import d'avis intrajournaliers ISO 20022 (`camt.054.001.08`) et d'extraits de fin de journée (`camt.053.001.08`), lettrage automatique des créances clients et tenue d'un grand livre en partie double strictement immuable basé sur le plan comptable suisse PME.

## Aperçu en action

La séquence ci-dessous illustre le cockpit interactif connecté à PostgreSQL : initialisation d'un jeu de données suisse, inspection en direct du bulletin QR-Bill SVG, gestion du compte d'attente `1090`, simulation de doublon `camt.054 → camt.053`, course critique `@Version` (`200` vs `409`), blocage XXE (`422`) et balance de vérification équilibrée.

![Démonstration du cockpit et du simulateur ISO 20022 / Concurrence](docs/media/demo-reconciliation.gif)

> Version vidéo HD (MP4, 1280×720) : [docs/media/demo-reconciliation.mp4](docs/media/demo-reconciliation.mp4)

## Pourquoi j'ai construit ce projet

La plupart des exemples de paiement s'arrêtent à la lecture d'un fichier XML ou à la mise à jour d'un simple statut `PAID`. Dans la pratique bancaire suisse, la vraie complexité vient des cas limites :

- Un même encaissement arrive en cours de journée dans un avis groupé `camt.054`, puis réapparaît le soir dans l'extrait `camt.053`.
- Un client règle une facture en plusieurs acomptes, verse un trop-perçu, paie sans référence QR ou envoie des euros pour une facture en CHF.
- Les extraits bancaires mélangent aussi des frais débités (`DBIT`), des annulations (`RvslInd=true`), des mouvements en attente (`PDNG`) et plusieurs comptes dans un même fichier.
- Une écriture comptable validée ne doit jamais être modifiée ni supprimée en place.

J'ai voulu concevoir une base de code Java 21 / Spring Boot 4 / PostgreSQL où ces règles métier sont modélisées explicitement dans le domaine et vérifiées sur une vraie base de données.

## Mes choix d'architecture

Les décisions d'architecture clés sont documentées dans les ADR :
- [ADR-001 : Grand livre en partie double immuable et triggers PostgreSQL](docs/adr/001-immutable-double-entry-ledger.md)
- [ADR-002 : Double idempotence et verrouillage optimiste](docs/adr/002-dual-layer-idempotency-and-optimistic-locking.md)
- [ADR-003 : Architecture hexagonale et garde-fous zéro flottant via ArchUnit](docs/adr/003-hexagonal-architecture-archunit-guards.md)

### 1. Cœur métier hexagonal contrôlé par ArchUnit

J'ai isolé le package `domain` de toute dépendance technique (aucun import Spring, JPA, Jackson ou parseur XML) et j'ai verrouillé cette frontière avec [HexagonalArchitectureTest](src/test/java/ch/jinyanshao/reconciler/architecture/HexagonalArchitectureTest.java). Les mêmes règles interdisent également tout champ `float` ou `double` dans `domain` et `adapter.out.persistence` afin de garder tous les montants en `BigDecimal` (`NUMERIC(19, 4)` côté PostgreSQL).

```mermaid
flowchart LR
    Client["Clients REST / Flux bancaire"] --> Web["adapter.in.web<br/>Contrôleurs + RFC 9457 + OpenAPI"]
    Web --> App["application.service<br/>Import idempotent, Retry @Version, File manuelle"]
    App --> Domain["domain<br/>Cœur Java 21 pur<br/>Money, SwissIban, QRR/SCOR, Moteur, Grand livre"]
    App --> OutPorts["application.port.out"]
    OutPorts --> Jpa["adapter.out.persistence<br/>JPA + Flyway + Triggers PG"]
    OutPorts --> Iso["adapter.out.iso20022<br/>Filtre XXE + Prowide camt.054/053"]
    OutPorts --> Qr["adapter.out.qrbill<br/>Codecrete QR-Bill PDF/SVG"]
    Jpa --> Pg[("PostgreSQL 16")]
```

### 2. ISO 20022 et standards de paiement suisses

- **Conformité SIX SPS 2025/2026** : je valide les IBAN CH/LI par contrôle Modulo 97 ISO 13616 (`02..98`), je distingue les QR-IBAN via la plage d'identifiants bancaires `30000–31999`, j'impose une référence QRR à 27 chiffres (Modulo 10 récursif) avec un QR-IBAN et une référence SCOR ISO 11649 (`RFxx`) avec un IBAN classique, ainsi que des adresses postales structurées.
- **Génération de QR-factures** : j'utilise `net.codecrete.qrbill:qrbill-generator` pour produire les bulletins PDF et SVG officiels en DE, FR, IT et EN, en CHF ou en EUR.
- **Sécurisation de l'import XML** : avant de confier un fichier à `pw-iso20022`, je borne le flux entrant à 5 Mo et j'exécute une pré-validation DOM qui bloque `DOCTYPE` et les entités externes (protection XXE et *Billion Laughs*), respecte l'encodage déclaré (y compris `ISO-8859-1`), ignore les écritures non comptabilisées (`PDNG` / `INFO`) et rejette les anciens schémas `.04` via des réponses RFC 9457 `ProblemDetail`.

![Exemple de QR-facture suisse générée en français avec référence QRR et QR-IBAN](docs/media/qrbill-fr-sample.png)

### 3. Double idempotence et gestion de la concurrence

- **Niveau lot (fichier)** : chaque fichier importé est identifié par son empreinte `SHA-256` et suit un cycle `IN_PROGRESS -> COMPLETED | FAILED`. Un fichier déjà traité est rejoué de façon idempotente sans double comptabilisation ; la reprise d'un lot `FAILED` passe par une prise de contrôle atomique CAS (`UPDATE ... SET status = 'IN_PROGRESS' WHERE id = :id AND status = 'FAILED'`) après analyse XML, avec recalcul déterministe des compteurs (`processed_entries` / `duplicate_entries`) et déduplication intra-lot.
- **Niveau transaction (inter-messages)** : chaque mouvement est protégé par une contrainte unique `(account_iban, idempotency_key)` par compte. Ainsi, un crédit reçu en `camt.054` puis repris dans le `camt.053` du soir est ignoré comme doublon, tandis que plusieurs transactions distinctes au sein d'une écriture groupée `<Ntry>` ne peuvent pas entrer en collision sur une référence de lot commune.
- **Verrouillage optimiste & métriques** : `invoices` et `reconciliation_records` portent chacun une colonne `@Version`. Chaque transaction bancaire est traitée dans sa propre frontière `REQUIRES_NEW` avec jusqu'à 5 tentatives bornées par défaut (1 initiale + 4 relances avec *jitter*), en exposant séparément `reconciler.optimistic_lock.conflicts`, `.retries` et `.exhausted` (`conflicts == retries + exhausted`). Sur l'affectation manuelle, les conflits `409 Conflict` échouent rapidement sans relance aveugle afin que l'opérateur revalide l'état courant de la facture et du compte d'attente `1090`.

### 4. Grand livre en partie double immuable (Plan comptable suisse PME)

Chaque `JournalEntry` vérifie dès sa construction qu'elle contient au moins deux lignes, une devise unique, des montants strictement positifs et `SOMME(DÉBIT) == SOMME(CRÉDIT)`. Côté base de données, des triggers PostgreSQL `BEFORE UPDATE OR DELETE` bloquent toute altération directe de `journal_entries` et `journal_lines`, et un index unique partiel empêche de contre-passer deux fois la même écriture.

| Événement métier | Débit | Crédit |
| :--- | :--- | :--- |
| Émission de facture | `1100 Créances clients` | `3000 Chiffre d'affaires` |
| Paiement exact ou partiel | `1020 Banque` | `1100 Créances clients` |
| Trop-perçu | `1020 Banque` | `1100 Créances clients` + `2050 Trop-perçus clients` |
| Encaissement non identifié | `1020 Banque` | `1090 Compte d'attente` |
| Affectation manuelle du suspens | `1090 Compte d'attente` | `1100 Créances clients` (+ `2050` si excédent) |
| Frais bancaires (`DBIT`) | `6940 Frais bancaires` | `1020 Banque` |
| Annulation / correction | Écriture inverse (`REVERSAL`) | Liée par `reversal_of_entry_id` |

## Lancer le projet en local

### Prérequis

- Docker (pour PostgreSQL et Testcontainers)
- Java 21+ (le wrapper Maven `./mvnw` est inclus, aucune installation locale de Maven n'est requise)

### Exécuter la suite complète de vérification

Cette commande lance les tests unitaires, les règles ArchUnit, les migrations Flyway sur un conteneur PostgreSQL 16 réel (Testcontainers), les tests d'intégration et de concurrence multi-thread, ainsi que les seuils de couverture JaCoCo (≥ 85 % global et par package cœur) :

```bash
./mvnw verify
```

### Qualité et couverture de tests

En CI GitHub Actions, **54 tests exécutés** (sur 57 découverts ; 3 bancs de matrice PostgreSQL 16 opt-in via `-Dpg16.lab=true` sont ignorés par défaut) passent sans échec (ArchUnit, domaine, parseur ISO 20022, générateur QR-Bill et intégration Testcontainers PostgreSQL 16 incluant des tests de concurrence à barrière déterministe). La couverture de lignes globale mesurée par JaCoCo atteint **89,6 %** (`2 004 / 2 237` lignes ; branches : `66,1 %`), avec chaque package cœur au-dessus de 85 % (`application.service` : 88,9 %, `domain.model` : 86,4 %, `domain.service` : 93,3 %).

![Rapport de couverture JaCoCo par package](docs/media/jacoco-coverage.png)

### Démarrer l'API avec PostgreSQL

```bash
docker compose up -d postgres
./mvnw spring-boot:run
```

Une fois le service démarré :

- **Cockpit & Chaos Sandbox** : `http://localhost:8080/` (cliquez sur **Démo Suisse** dans la barre latérale pour initialiser un jeu de données complet)
- Interface Swagger : `http://localhost:8080/swagger-ui.html`
- Spécification OpenAPI : `http://localhost:8080/v3/api-docs`
- Santé et métriques : `http://localhost:8080/actuator/health`, `http://localhost:8080/actuator/metrics`, `http://localhost:8080/actuator/prometheus` (métriques métier `reconciler.*` et traçabilité d'audit `X-Actor` sur les résolutions et contre-passations)

### Tester le scénario complet en une commande

Avec le service lancé en local, ce script crée une nouvelle facture CHF avec référence QRR valide, télécharge sa QR-facture PDF en français, importe deux fois un avis `camt.054.001.08` identique (pour observer `idempotentReplay: true` au second appel) et affiche la balance de vérification CHF équilibrée :

```bash
./scripts/demo.sh
```

## Cockpit interactif & Chaos Sandbox

Le service embarque une interface d'exploitation et d'audit (`src/main/resources/static/`) directement servie sur `http://localhost:8080/` :

- **Factures & QR-Bill (vue maître-détail)** : inspection des créances et rendu SVG/PDF SIX en temps réel (`FR` / `DE` / `IT` / `EN`).
- **Simulateur ISO 20022 & Concurrence** : injection de flux `camt.054` / `camt.053` (acompte, trop-perçu, doublon, attaque XXE `422`) et course critique à 2 threads parallèles (`@Version` : `200 OK` vs `409 Conflict`).
- **Journal & Balance PME** : balance de vérification en temps réel (`DÉBIT == CRÉDIT`) et écritures immuables avec contre-passation (`REVERSAL`).

![Vue maître-détail des factures et aperçu QR-Bill SVG](docs/media/cockpit-invoices-qrbill.png)

![Simulateur ISO 20022 et course critique @Version (200 vs 409)](docs/media/cockpit-simulator-race.png)

![Balance suisse PME et journal comptable immuable](docs/media/cockpit-ledger-balance.png)

## Aperçu de l'API REST

![Documentation interactive OpenAPI 3.1 dans Swagger UI](docs/media/swagger-ui.png)

| Méthode | Endpoint | Rôle |
| :--- | :--- | :--- |
| `POST` | `/api/v1/invoices` | Émettre une facture suisse (QRR ou SCOR) et passer `Dt 1100 / Ct 3000` |
| `GET` | `/api/v1/invoices` | Lister les factures (`?status=OPEN\|PARTIALLY_PAID\|PAID\|OVERPAID\|CANCELLED`) |
| `GET` | `/api/v1/invoices/{id}` | Consulter les montants, le statut et la version `@Version` d'une facture |
| `POST` | `/api/v1/invoices/{id}/cancel` | Annuler une facture `OPEN` et ajouter une écriture de contre-passation |
| `GET` | `/api/v1/invoices/{id}/qrbill` | Générer la QR-facture SIX (`?format=PDF\|SVG&language=DE\|FR\|IT\|EN`) |
| `POST` | `/api/v1/reconciliation/import` | Importer un fichier `camt.054.001.08` ou `camt.053.001.08` (`multipart/form-data`) |
| `POST` | `/api/v1/reconciliation/import/xml` | Soumettre un corps XML ISO 20022 brut (`application/xml`) |
| `GET` | `/api/v1/reconciliation/batches` | Lister les lots importés avec leur statut et compteurs de doublons |
| `GET` | `/api/v1/reconciliation/manual-review` | Consulter la file des encaissements en attente et annulations signalées, avec suggestions de lettrage classées par score de confiance |
| `POST` | `/api/v1/reconciliation/manual-review/{recordId}/allocate` | Affecter manuellement un montant en attente à une facture ouverte |
| `POST` | `/api/v1/reconciliation/manual-review/{recordId}/acknowledge` | Acquitter un élément de revue sans solde en attente (ex. annulation bancaire) |
| `GET` | `/api/v1/ledger/entries` | Lister les écritures immuables du grand livre |
| `POST` | `/api/v1/ledger/entries/{entryId}/reverse` | Enregistrer une contre-passation inverse (protégée contre les doublons) |
| `GET` | `/api/v1/ledger/trial-balance` | Calculer la balance de vérification PME en temps réel (`?currency=CHF\|EUR`) |
| `POST` | `/api/v1/sandbox/seed` | Réinitialiser et charger un jeu de données suisse de démonstration (si `reconciler.sandbox.enabled=true`) |
| `POST` | `/api/v1/sandbox/reset` | Vider les tables transactionnelles du sandbox |

## Licence

MIT — voir [LICENSE](LICENSE).
