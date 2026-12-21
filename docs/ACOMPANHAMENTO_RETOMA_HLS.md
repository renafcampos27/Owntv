# Acompanhamento da retoma HLS na OwnTV

Registo de 2 de dezembro de 2026. A decisão de manter a alteração é provisória até haver resultados na Xiaomi.

## Evidência e estado atual

O utilizador observou a mesma sequência de microcortes de imagem e som noutra aplicação, antes de a OwnTV receber a correção. Isto aponta para uma origem comum, provavelmente o fornecedor, e deixa em aberto se a OwnTV consegue tornar a recuperação mais fluida. O comportamento da nova versão ainda não foi confirmado na box.

A correção aplica-se ao direto HLS de rede no ExoPlayer. Perante pelo menos três episódios de esgotamento do buffer em oito segundos, com 600 ms de espera acumulada e até meio segundo de conteúdo disponível, aguarda uma vez por uma reserva de 1,5 segundos de conteúdo. O limite é de 1,5 segundos de espera adicional. Um corte isolado continua a retomar imediatamente. A correção mantém a transmissão atual.

A compilação debug e 126 testes dirigidos passaram. O Core que introduziu a alteração está identificado no ficheiro `core-source-lock.json` pelo SHA-256 `166c85b946f8d876e3a23f4ad67b5d80ba7ad8b5f6dfa0cf0b0a881cd6daff05`. O ponto de comparação anterior à alteração é `8823151e7c5ca2523a801b40022af343913d08372e9e1e9e44d915af99d64556`.

## Decisão quando o problema voltar

- **Manter** se a pausa curta substituir os soluços por reprodução mais contínua, com comportamento normal nos canais e períodos saudáveis.
- **Reverter apenas a retoma adaptativa** se a pausa aumentar e os soluços regressarem logo a seguir, ou se houver regressões atribuíveis à alteração. Preservar todas as correções posteriores ao isolar a reversão.
- **Continuar em observação** se a falha do fornecedor ainda não tiver voltado a aparecer. Uma sessão normal nessa situação é um bom controlo, mas não permite medir o efeito da recuperação.

Ao voltar a falar destes cortes, confirmar se a nova versão já foi testada e se a imagem e o som ficaram mais fluidos, se as pausas aumentaram ou se surgiu outro problema. Com registos disponíveis, comparar o mesmo canal e versão durante a ocorrência.

## Revisão das fases seguintes

**11 de dezembro de 2026 — Cortes repetidos em HLS/TS.** No direto de rede, a app reabre no segundo corte dentro de 60 segundos ou no terceiro corte dentro de 5 minutos. A primeira interrupção conta nos dois casos. Cada corte exige uma retoma real antes de contar outro. A app fecha os pedidos anteriores antes de abrir no mesmo formato, respeita a espera pedida pelo fornecedor e reinicia a contagem ao trocar de transmissão, pausar ou procurar outra posição. Durante o teste na Xiaomi, comparar a fluidez após a reabertura e verificar se houve alguma pausa mais longa ou regressão. O diagnóstico detalhado regista o número de cortes e o intervalo até à reabertura.

**2A — Diagnóstico em «Marcar corte», implementado.** O relatório inclui o número de cortes e a duração acumulada que ativaram a reserva. Quando a espera termina pelo controlo de buffer, inclui também a duração observada, o buffer disponível e o motivo da retoma. `targetReached=true` indica que havia conteúdo suficiente. `targetReached=false` indica que a espera atingiu o limite. Se só aparecer o início, o relatório não tem um fim registado para aquela espera. A exportação inclui apenas dados técnicos da transmissão marcada, sem URLs nem credenciais. O comportamento da reprodução e os pedidos de rede permanecem iguais.

**2B — Retomar na janela HLS quando a posição saiu dela.** Útil quando o ExoPlayer confirma `ERROR_CODE_BEHIND_LIVE_WINDOW`. Nesse caso, uma tentativa na posição predefinida pode substituir uma reconexão completa. Um salto pode perder alguns segundos e uma deteção demasiado ampla pode interromper uma transmissão que estava a recuperar. Aplicar apenas ao direto afetado e ao erro confirmado, uma vez por incidente e dentro do orçamento existente. Se falhar, continuar pela recuperação atual. Manter pendente até haver evidência desse erro ou um ensaio que reproduza o caso concreto. [Documentação do Media3](https://developer.android.com/media/media3/exoplayer/live-streaming#behindlivewindowexception-and-error_code_behind_live_window)

**Troca de versão HLS.** Continua reservada para o último recurso. Só considera uma versão diferente do mesmo canal, quando o utilizador tem as alternativas ativas, depois de libertar a ligação anterior e respeitando a espera pedida pelo fornecedor.
