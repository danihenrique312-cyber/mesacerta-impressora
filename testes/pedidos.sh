#!/bin/bash
# Testa o caminho inteiro do pedido, do servidor ao papel, num celular virtual, com servidor e
# impressora de mentira (servidor_falso.py). Uso: pedidos.sh [app com a impressora de mentira]
# LONGO=sim deixa a impressora 10 minutos desligada (o app antigo desistia em 9).
set -u
APK=${1:-falsa.apk}
. "$(dirname "$0")/comum.sh"
toques() { adb logcat -b events -d | grep 'notification_alert' | grep -cE '\|1003\|[^,]*,[01],1'; } # quantas vezes tocou

comecar

# ---- Primeira vez no celular: recusar as permissões não pode derrubar o app
if [ "$(sh_ getprop ro.build.version.sdk)" -ge 31 ]; then
  adb uninstall "$PKG" >/dev/null 2>&1; adb install "$APK" >/dev/null 2>&1
  abrir; sleep 3
  for _ in 1 2 3 4 5 6; do case "$(na_frente)" in *[Pp]ermission*) tocar com.android.permissioncontroller:id/permission_deny_button; sleep 2;; esac; done
  sleep 2; confere "1. recusou as permissões: o app não fecha" "0" "$(travou)"
  contem "   a tela diz o que falta" "Falta permitir o Bluetooth" "$(ver_tela textoPendencia)"
  adb shell input keyevent KEYCODE_HOME; adb logcat -c
fi

# ---- A impressora Bluetooth de verdade, sem nenhuma impressora por perto
if [ -f real.apk ] && [ "$APK" = falsa.apk ]; then
  ligar real.apk
  FDS=$(sh_ ls "/proc/$(pid)/fd" | wc -l); P=$(pid)
  c "novo?mesa=R1" >/dev/null
  if [ "$TEM_BT" -gt 0 ]; then a=$(espera_aviso "1 pedido sem imprimir" 240); else a=$(espera_aviso "1 pedido sem imprimir" 60); fi
  contem "2. sem impressora por perto, avisa" "A impressora não responde" "$a"
  sleep 60; confere "   o app continua o mesmo, sem travar" "$P 0" "$(pid) $(travou)"
  DEPOIS=$(sh_ ls "/proc/$(pid)/fd" | wc -l)
  if [ $((DEPOIS - FDS)) -lt 12 ]; then certo "   conexões que não deram certo são fechadas ($FDS → $DEPOIS arquivos abertos)"; else ruim "   conexões ficando abertas ($FDS → $DEPOIS)"; fi
  diz "   contou ao painel: $(c eventos | grep '^falhou' | head -1 | cut -c1-150)"
  c "cancelar?mesa=R1" >/dev/null
fi

# ---- Daqui em diante, com a impressora de mentira
ligar "$APK"
c "novo?mesa=1" >/dev/null
saiu 1 20 "3. pedido normal"
sleep 3; confere "   o painel sabe que saiu" "impresso" "$(c "pedido?mesa=1")"
confere "   sem aviso nenhum" "" "$(aviso 1003)"

abrir; sleep 4
tocar "$PKG:id/botaoTeste" || ruim "   não achei o botão de imprimir um teste"
saiu TESTE 12 "   botão Imprimir um teste"; sleep 2
contem "   o papel" "Se este papel saiu inteiro" "$(c "texto?mesa=TESTE" | tr -s ' /' ' ' | cut -c1-140)"; contem "   a tela" "Teste impresso" "$(ver_tela textoStatus)"
c "modo?impressora=fora" >/dev/null; sleep 1; tocar "$PKG:id/botaoTeste"; sleep 9
contem "   com a impressora desligada, a tela diz" "O teste não saiu" "$(ver_tela textoStatus)"
adb shell input keyevent KEYCODE_HOME

adb logcat -b events -c; c "modo?impressora=fora" >/dev/null
c "novo?mesa=2" >/dev/null
contem "4. impressora desligada: avisa" "1 pedido sem imprimir" "$(espera_aviso '1 pedido sem imprimir' 60)"
# O celular virtual do Android 10 às vezes liga com todos os avisos mudos: aí não dá para conferir o som.
sh_ dumpsys notification | grep -q 'mDisableNotificationEffects=true' && MUDO=sim || MUDO=nao
confere_som() { if [ $MUDO = sim ]; then diz "--      $1: este celular virtual está mudo, não dá para conferir"; else confere "$1" "$2" "$(toques)"; fi; }
sleep 2; confere_som "   com som" "1"
diz "   canal: $(sh_ dumpsys notification | grep -m1 "mId='mesacerta_parado'" | grep -oE "mImportance=[0-9]|mSound=[^,]*" | paste -sd' ') | som padrão do celular: $(sh_ settings get system notification_sound) | volume: $(sh_ dumpsys audio | grep -A4 'STREAM_NOTIFICATION' | grep -m1 -oE 'Current:.*' | cut -c1-60) | $(adb logcat -b events -d | grep 'notification_alert' | grep '|1003|' | tail -1 | sed 's/.*notification_alert/notification_alert/' | cut -c1-110)"
c "novo?mesa=3" >/dev/null
contem "   mais um pedido" "2 pedidos sem imprimir" "$(espera_aviso '2 pedidos sem imprimir' 30)"
sleep 2; confere_som "   toca de novo" "2"
sleep 20; confere_som "   e não fica apitando" "2"
c "modo?impressora=ligada" >/dev/null
saiu 2 140 "   ligaram a impressora: pedido 2"; saiu 3 15 "   pedido 3"
espera_sem_aviso 10 && certo "   o aviso some" || ruim "   o aviso ficou: $(aviso 1003)"

c "modo?impressora=fora" >/dev/null; c "novo?mesa=4" >/dev/null; sleep 75
tentativas() { c eventos | grep -c 'Mesa 4: tentativa'; }
ANTES=$(tentativas); abrir # sem isto, a próxima tentativa seria uns 40 s depois
for _ in $(seq 1 20); do [ "$(tentativas)" -gt "$ANTES" ] && break; sleep 1; done
[ "$(tentativas)" -gt "$ANTES" ] && certo "5. abriram o app: testa na hora" || ruim "5. abriram o app e ele não testou na hora"
c "modo?impressora=ligada" >/dev/null
saiu 4 35 "   e só depois ligaram a impressora: não espera 2 minutos"; adb shell input keyevent KEYCODE_HOME

c "modo?impressora=fora" >/dev/null; c "novo?mesa=5" >/dev/null; sleep 100
P=$(pid); adb shell kill -9 "$P"; sleep 6
c "modo?impressora=ligada" >/dev/null
saiu 5 60 "6. reiniciaram o app com pedido esperando"

c "modo?servidor=fora" >/dev/null; c "novo?mesa=6" >/dev/null; sleep 20
c "modo?servidor=ok" >/dev/null
saiu 6 20 "7. servidor voltou"

c "modo?confirmar=0" >/dev/null; c "novo?mesa=7" >/dev/null
saiu 7 20 "8. servidor não confirma que saiu"
sleep 45; P=$(pid); adb shell kill -9 "$P"; sleep 45
confere "   não sai de novo, nem reiniciando o app" "1" "$(c "papeis?mesa=7")"
c "modo?confirmar=1" >/dev/null; sleep 40
confere "   depois confirma" "impresso" "$(c "pedido?mesa=7")"

c "modo?impressora=fora" >/dev/null; c "novo?mesa=8" >/dev/null; sleep 8
c "reimprimir?mesa=8" >/dev/null; sleep 12
confere "9. mandaram reimprimir com a impressora desligada: continua pendente" "pendente" "$(c "pedido?mesa=8")"
c "modo?impressora=ligada" >/dev/null
saiu 8 140 "   e sai quando ela volta"

c "modo?impressora=fora" >/dev/null; c "novo?mesa=9" >/dev/null; sleep 25
c "modo?impressora=ligada" >/dev/null; c "reimprimir?mesa=9" >/dev/null
saiu 9 15 "10. reimpressão pelo painel"; sleep 30

c "modo?impressora=fora" >/dev/null; c "novo?mesa=10" >/dev/null; sleep 5; c "novo?mesa=11" >/dev/null; sleep 40
c "cancelar?mesa=10" >/dev/null; sleep 8 # se ele estivesse sendo testado bem nessa hora, ainda sairia
c "modo?impressora=ligada" >/dev/null
saiu 11 140 "11. cancelaram um pedido que esperava: o outro"; sleep 3
confere "    o cancelado não sai" "0" "$(c "papeis?mesa=10")"

c "novo?mesa=12&minutos=25" >/dev/null
saiu 12 20 "12. pedido de 25 minutos atrás"
contem "    o papel diz a hora do pedido" "PEDIDO FEITO AS $(TZ=$(sh_ getprop persist.sys.timezone) date -d '25 minutes ago' +%H:)" "$(c "texto?mesa=12" | cut -c1-90)"

if [ "$TEM_BT" -gt 0 ]; then
  adb logcat -b events -c; adb shell svc bluetooth disable >/dev/null 2>&1
  contem "13. desligaram o Bluetooth: avisa antes do pedido" "Ligue o Bluetooth" "$(espera_aviso 'Ligue o Bluetooth' 25)"
  c "novo?mesa=13" >/dev/null
  contem "    chegou pedido" "1 pedido sem imprimir | O Bluetooth" "$(espera_aviso '1 pedido sem imprimir | O Bluetooth' 25)"
  abrir; sleep 4
  contem "    abrir o app pede para ligar" "bluetooth" "$(na_frente)"
  tocar android:id/button1 || ruim "    não achei o botão de permitir"
  saiu 13 40 "    ligaram pela tela do app"
  espera_sem_aviso 10 && certo "    o aviso some" || ruim "    o aviso ficou: $(aviso 1003)"
  adb shell input keyevent KEYCODE_HOME
fi

c "modo?impressora=presa" >/dev/null; c "novo?mesa=14" >/dev/null
contem "14. impressora parou no meio: avisa" "parou no meio" "$(espera_aviso 'parou no meio' 230)"
c "modo?impressora=ligada" >/dev/null
saiu 14 60 "    sai de novo, inteiro"

c "modo?impressora=presa" >/dev/null; c "novo?mesa=17" >/dev/null; sleep 10
adb shell am stopservice -n "$SVC" >/dev/null 2>&1; sleep 15; c "modo?impressora=ligada" >/dev/null
saiu 17 30 "16. desligaram e ligaram a impressão com um pedido saindo"; sleep 25
confere "    sai uma vez só" "1" "$(c "papeis?mesa=17")"

if [ "${LONGO:-nao}" = sim ]; then
  c "modo?impressora=fora" >/dev/null; c "novo?mesa=15" >/dev/null; sleep 600
  c "modo?impressora=ligada" >/dev/null
  saiu 15 140 "15. 10 minutos com a impressora desligada"
  contem "    o papel diz a hora do pedido" "PEDIDO FEITO AS" "$(c "texto?mesa=15" | cut -c1-90)"
fi

terminar Pedidos
