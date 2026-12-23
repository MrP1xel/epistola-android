<img src="docs/icon.svg" width="96" alt="">

# Epistola

**Un logiciel de messagerie libre pour tablettes et téléphones Android**, inspiré de Geary. *Epistola* veut dire « la lettre » en latin.

Epistola réunit vos comptes email dans une interface à trois panneaux sur tablette (dossiers, conversations, lecture), et à onglets sur téléphone. Elle parle directement à votre fournisseur de messagerie (IMAP et SMTP), sans serveur intermédiaire, sans publicité et sans traceur.

**[Télécharger l'APK (version 1.0.0)](https://github.com/MrP1xel/epistola-android/releases/download/v1.0.0/epistola-1.0.0.apk)** · [Toutes les versions](https://github.com/MrP1xel/epistola-android/releases) · Android 8.0 ou plus récent · [Installer](#installer) · [Compiler soi-même](#compiler-lapk-soi-même) · [Confidentialité](PRIVACY.md)

![Epistola sur une tablette : dossiers, conversations et lecture](docs/capture.png)

> **Epistola et Geary.** Epistola s'inspire de l'interface et des fonctions de [Geary](https://gitlab.gnome.org/GNOME/geary), le client de messagerie libre pour GNOME, à travers sa version modifiée [geary-customized](https://github.com/MrP1xel/geary-customized). Geary est écrit en Vala avec GTK, qui n'existe pas sur Android : Epistola est donc une réécriture en Kotlin et Jetpack Compose. **Epistola n'est affiliée ni au projet Geary, ni à GNOME**, et n'est pas approuvée par eux. Voir [Crédits](#crédits).

## Fonctions

- Sur tablette : trois panneaux redimensionnables, deux en portrait
- Sur téléphone : un écran à la fois, avec les onglets Réception, Non lus, Suivis et Dossiers. L'adresse en haut de la liste change de compte, ou les réunit tous.
- [Suivi des colis](#suivi-des-colis) d'Amazon et des transporteurs, dans la liste et dans une boîte « Colis »
- Ajout d'un compte Google déjà présent sur l'appareil, sans mot de passe
- Plusieurs comptes IMAP, boîtes de réception réunies et boîtes intelligentes
- Conversations, recherche (`from:`, `subject:`, `is:unread`…), brouillons et pièces jointes
- « Toujours accepter cet expéditeur » : ses emails classés en spam reviennent dans la boîte de réception, sauf si son adresse semble imitée
- Glisser pour archiver ou supprimer, avec annulation
- Thèmes de couleurs, polices, couleurs de dossiers
- Images distantes bloquées par défaut, désabonnement, logos des expéditeurs authentifiés

### Suivi des colis

Les emails de livraison affichent une pastille à la place de l'aperçu : l'état actuel du colis, le jour prévu et quatre traits pour les étapes (commandé, expédié, en livraison, livré).

La boîte **Colis**, sous « Tous les non lus », réunit les colis de tous vos comptes, la prochaine livraison en premier. Touchez un colis pour ouvrir son dernier email, ou une étape pour ouvrir le sien. Les colis livrés, annulés ou sans nouvelles depuis 30 jours passent dans **Historique**, qui remonte à 120 jours.

Sont reconnus : Amazon, Colissimo, La Poste, Chronopost, Mondial Relay, Relais Colis, Colis Privé, DPD, GLS, UPS, DHL, FedEx et TNT. Tout est lu dans les emails déjà téléchargés, sur votre appareil : Epistola ne contacte ni Amazon ni les transporteurs.

## Limites connues

- Outlook, Hotmail et Microsoft 365 ne fonctionnent pas : ils exigent une connexion OAuth.
- Yahoo et iCloud demandent un mot de passe d'application, et Gmail aussi si vous ne passez pas par le compte de l'appareil.
- La recherche porte sur les messages déjà téléchargés.
- L'interface est en français uniquement.

## Installer

1. Sur l'appareil, ouvrez la page [Releases](https://github.com/MrP1xel/epistola-android/releases/latest) et touchez le fichier `.apk`, dans **Assets**.
2. Ouvrez le fichier depuis **Téléchargements**.
3. Android demande d'autoriser cette source : touchez **Paramètres**, activez l'autorisation, puis revenez en arrière.
4. Touchez **Installer**. Vous pouvez ensuite retirer l'autorisation.

Google Play Protect peut avertir que le développeur est inconnu, car l'application ne vient pas du Play Store. **Plus de détails** permet d'installer quand même. Ne le faites que si vous avez téléchargé l'APK depuis ce dépôt.

Pour vérifier le fichier avant de l'installer, téléchargez aussi `SHA256SUMS` dans le même dossier :

```bash
sha256sum -c SHA256SUMS
```

### Par câble USB

Avec le débogage USB activé sur la tablette :

```bash
adb install epistola-1.0.0.apk
```

Sur les tablettes Xiaomi et Redmi, activez aussi **Installer via USB** dans les options pour les développeurs. Désactivez ces deux réglages après l'installation.

### Ajouter un compte

**Choisir un compte de l'appareil** ouvre la liste des comptes connus d'Android. Un compte Google se connecte sans mot de passe, après votre accord. Pour les autres, l'adresse et les serveurs connus sont remplis, mais Android ne transmet jamais le mot de passe : il reste à le saisir.

Sinon, saisissez l'adresse :

| Fournisseur | Mot de passe à utiliser |
|---|---|
| Gmail | Un [mot de passe d'application](https://myaccount.google.com/apppasswords) (la validation en deux étapes doit être activée) |
| Yahoo, iCloud | Un mot de passe d'application, à créer dans les réglages de sécurité du compte |
| Autres fournisseurs IMAP | En général, le mot de passe habituel |
| Outlook, Hotmail, Microsoft 365 | Ne fonctionne pas encore |

Si les serveurs ne sont pas trouvés, saisissez-les sous **Serveurs et options**.

## Compiler l'APK soi-même

### 1. Préparer

Il faut Git, un **JDK 17** et le **SDK Android** avec la plateforme 36. [Android Studio](https://developer.android.com/studio) installe le SDK. Gradle se télécharge tout seul.

```bash
git clone https://github.com/MrP1xel/epistola-android.git
cd epistola-android
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
```

Adaptez le chemin si votre SDK est ailleurs.

### 2. Compiler pour essayer

```bash
./gradlew :app:assembleDebug
```

L'APK est dans `app/build/outputs/apk/debug/app-debug.apk`. Il est signé avec une clé de test et s'installe directement.

### 3. Compiler une version à distribuer

Créez d'abord votre clé, **hors du dépôt**. `keytool` est fourni avec le JDK :

```bash
mkdir -p ~/cle-epistola
keytool -genkeypair -keystore ~/cle-epistola/release.jks -storetype PKCS12 -alias epistola -keyalg RSA -keysize 4096 -validity 18250
```

Puis créez `~/cle-epistola/keystore.properties` :

```properties
storeFile=release.jks
storePassword=votre mot de passe
keyAlias=epistola
```

Et compilez :

```bash
./gradlew :app:assembleRelease -Pepistola.signing=$HOME/cle-epistola/keystore.properties
```

L'APK signé est dans `app/build/outputs/apk/release/`. Sans clé, il porte le suffixe `-unsigned` et Android refuse de l'installer.

Gardez votre clé et ne la publiez jamais : sans elle, impossible de mettre à jour une version déjà installée. Votre clé étant différente de celle de l'APK de ce dépôt, désinstallez l'une des versions avant d'installer l'autre.

### 4. Autoriser la connexion par compte Google

Google n'accepte que les applications déclarées dans sa console. Sans cette étape, tout fonctionne sauf la connexion sans mot de passe.

1. Dans la [console Google Cloud](https://console.cloud.google.com/auth/overview), créez un projet, configurez l'écran de consentement (audience externe) et activez l'API Gmail.
2. Dans **Clients**, créez un client OAuth de type **Android** avec le nom de package `io.github.mrp1xel.epistola` et l'empreinte SHA-1 de votre clé :

   ```bash
   keytool -list -v -keystore ~/cle-epistola/release.jks -alias epistola
   ```
3. Dans **Audience**, passez l'application en production. En mode test, seuls les utilisateurs déclarés peuvent se connecter.

Il n'y a aucun identifiant à copier dans le code. Tant que Google n'a pas validé l'application, il affiche un avertissement à la connexion et limite le nombre d'utilisateurs à 100.

### 5. Lancer les tests

```bash
./gradlew :app:testReleaseUnitTest
```

## Organisation

| Fichier | Rôle |
|---|---|
| `Engine.kt` | IMAP et SMTP : synchronisation, IDLE, actions en attente, envoi |
| `Db.kt` | Base SQLite : comptes, dossiers, messages, conversations, compteurs |
| `Parcels.kt` | Reconnaissance et regroupement des emails de colis |
| `DeviceAccounts.kt` | Comptes de l'appareil et jetons de connexion Google |
| `Mime.kt` | Lecture et fabrication des messages |
| `Query.kt`, `HeaderTools.kt` | Recherche, désabonnement, authentification, liens vidéo et cartes |
| `MainViewModel.kt` | État de l'interface et actions |
| `Sidebar.kt`, `ConversationList.kt`, `Reader.kt`, `Composer.kt`, `Settings.kt`, `About.kt`, `ParcelsPane.kt` | Les écrans |
| `Phone.kt`, `PhoneComposer.kt` | L'interface du téléphone |
| `testserver/` | Serveur de messagerie local avec deux comptes fictifs, pour les essais |

## Sécurité

- Les mots de passe sont chiffrés avec une clé du Keystore Android.
- Le contenu des emails s'affiche sans JavaScript, et sans accès au réseau tant que les images distantes ne sont pas demandées.
- Les lecteurs YouTube et les cartes Google Maps, affichés à part, contactent Google. Ils se désactivent dans les Préférences.

## Essayer sans vrai compte

```bash
./gradlew :testserver:run
```

Dans l'émulateur : `alice@exemple.test`, mot de passe `secret`, serveur `10.0.2.2`, IMAP 3143, SMTP 3025, sans chiffrement.

## Confidentialité

Pas de serveur, pas de publicité, pas de traceur. Détails dans [PRIVACY.md](PRIVACY.md).

## Crédits

Epistola n'existerait pas sans [Geary](https://gitlab.gnome.org/GNOME/geary), dont elle reprend les idées, l'organisation de l'interface et la syntaxe de recherche. Merci à ses auteurs : la Yorba Foundation, la Software Freedom Conservancy, Michael Gratton et tous les contributeurs du projet GNOME. La liste est dans [CREDITS.md](CREDITS.md).

## Licence

Epistola est distribuée sous **GNU LGPL, version 2.1 ou ultérieure**, la même licence que Geary. Le texte complet est dans [LICENSE](LICENSE). Vous pouvez utiliser, modifier et redistribuer l'application selon ses termes. Elle est fournie **sans aucune garantie**.

L'icône est une création originale, sous la même licence. Les composants tiers gardent leurs propres licences : voir [CREDITS.md](CREDITS.md), ou **Préférences > Licences** dans l'application.
