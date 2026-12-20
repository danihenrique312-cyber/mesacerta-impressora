#!/bin/bash
# Fotos da tela do app num celular de tamanho comum, em cada situação.
set -u
PKG=com.mesacerta.impressora.debug; CLS=com.mesacerta.impressora; SVC=$PKG/$CLS.ServicoImpressao
c() { curl -s "http://127.0.0.1:8099/c/$1"; }
foto() { adb exec-out screencap -p > "fotos/$1.png"; echo "$1 $(stat -c %s fotos/$1.png)"; }
abrir() { adb shell am start -W -n "$PKG/$CLS.MainActivity" >/dev/null 2>&1; }
mkdir -p fotos; python3 testes/servidor_falso.py & S=$!; trap 'kill $S' EXIT
adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
adb shell wm size 1080x2280; adb shell wm density 420; sleep 5
adb shell svc bluetooth enable; sleep 3
adb install falsa.apk >/dev/null 2>&1; abrir; sleep 4; foto 01-pede-permissao
for _ in 1 2 3; do adb shell input keyevent KEYCODE_BACK; sleep 1; done; abrir; sleep 3; foto 02-depois-de-voltar
adb uninstall $PKG >/dev/null 2>&1; adb install -g falsa.apk >/dev/null 2>&1; abrir; sleep 4; foto 03-sem-impressora-pareada
adb shell input swipe 540 1700 540 500 300; sleep 1; foto 04-parte-de-baixo
adb shell input keyevent KEYCODE_HOME; adb shell am force-stop $PKG
printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map><string name=\"impressora_mac\">00:11:22:33:44:55</string><string name=\"impressora_nome\">Teste</string><string name=\"restaurante_slug\">boteco-do-ze</string><string name=\"chave_equipe\">codigo-de-teste</string><boolean name=\"servico_ativo\" value=\"true\" /></map>\n" > /tmp/p.xml
adb push -q /tmp/p.xml /data/local/tmp/p.xml >/dev/null 2>&1; adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs; cat /data/local/tmp/p.xml > shared_prefs/mesacerta_impressora.xml'"
adb shell dumpsys deviceidle whitelist "+$PKG" >/dev/null; abrir; sleep 6; foto 05-ligado
adb shell input swipe 540 1700 540 500 300; sleep 1; foto 06-ligado-embaixo
adb shell input keyevent KEYCODE_HOME; c "modo?impressora=fora"; c "novo?mesa=5"; c "novo?mesa=8"; sleep 32; foto 07-aviso-chegando; adb shell cmd statusbar expand-notifications; sleep 3; foto 08-aviso-impressora; adb shell cmd statusbar collapse
abrir; sleep 5; adb shell input swipe 540 1700 540 500 300; sleep 1; foto 09-app-com-pedido-esperando; adb shell input keyevent KEYCODE_HOME
adb shell svc bluetooth disable; sleep 9; adb shell cmd statusbar expand-notifications; sleep 3; foto 10-aviso-bluetooth; adb shell cmd statusbar collapse; abrir; sleep 4; foto 11-pede-para-ligar; adb shell input keyevent KEYCODE_BACK; sleep 2; foto 12-bluetooth-desligado
ls -la fotos
