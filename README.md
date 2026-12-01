# PokéDive pour Android (conteneur perso)

APK « conteneur » qui ouvre [pokedive.com](https://pokedive.com) en plein écran, pensé pour les consoles
Android avec manette intégrée (AYN Thor, Odin, Retroid…).

- WebView plein écran, paysage, écran toujours allumé.
- **Passerelle manette native** : les touches et sticks Android sont lus par l'appli puis exposés au jeu
  via `navigator.getGamepads()` (mapping « standard », comme une manette Xbox dans Chrome).
  Stick gauche / croix = déplacement, stick droit = visée, gâchettes analogiques, vibration.
- Retour = Échap dans le jeu ; deux appuis rapides = quitter.
- La connexion Google n'est pas possible dans une WebView (blocage Google) : utiliser e-mail / mot de passe ou Discord.

Usage personnel uniquement — le jeu et le site appartiennent à leurs auteurs.

Le build se fait automatiquement par GitHub Actions à chaque push (onglet *Actions* → artefact `PokeDive-android`).
