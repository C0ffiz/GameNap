# Plano: VALORANT completo, mira e avisos (depois da 2.4.0)

Pedido do usuário em 25/12/2026: **fazer tudo o que falta do Statics** (lista abaixo), mais **lista de desejos única**, **ritmo do passe** e
**criar a mira no app e mandar para o VALORANT**, como o [ValorantCC](https://github.com/weedeej/ValorantCC). As outras ideias (jogos grátis da
Steam, widget geral) ficaram de fora por escolha dele.

**Onde parou (26/12):** etapas 0 a 10 prontas e juntas na main como 2.5.0. Falta ver de verdade, com o usuário: Ao vivo com o jogo aberto, importar no
jogo um código de mira, abrir uma conversa com amigo, a janela do sorteio e os widgets (a sessão do PC só faz os três últimos com o ok dele).
Depois disso veio a 2.6.0: mira enviada direto (etapa 2). O resto está nas caixas vazias.

Como trabalhar: uma etapa por vez, na ordem. Cada uma termina com testes (`tools/dev.sh test`), capturas olhadas, commit e push no branch de
desenvolvimento, e a caixa marcada aqui com o que ficou de fora. Main só com o usuário aprovando. Compra nunca é testada; mudança em conta
real só reversível e desfeita em seguida. Continua proibido: travar ou escolher agente, sair de partida, falsificar patente/nível/presença,
revelar nome oculto, rotular jogadores ("deranker"), prever vitória. Lineups do tracker.gg, rede social/chat próprios, Wear OS e console: não.

## 0. Sondagem no autoteste (decide as etapas 2, 3, 6, 9 e 10)

O login atual pede só `account openid`. O ValoStax diz que com ele as configurações do jogo (onde fica a mira) respondem **403**; o
RadiantConnect pede mais permissões ao mesmo cliente web. Só o celular, com a conta real, responde. Tudo aqui só lê.
- [x] Rodou em 26/12 nas 6 contas: configurações 403; correio, grupo, chat e punições respondem. Ajustes > Autoteste, linhas "Valorant reach": mostra, por conta do VALORANT, o que cada endereço responde: configurações com o token atual e com um token de mais
      permissões (`link ban lol_region lol summoner offline_access`, sem as `riot://…`), correio, grupo (`glz`), chat (PAS), punições e ranking.

## 1. Desejos e passe

- [x] Lista de desejos única: vale para todas as contas; o aviso diz em qual conta a skin apareceu. Junta as listas que já existem.
- [x] Desejos também para sprays, cartões, chaveiros e títulos (loja de acessórios); um desejo some quando o item é comprado.
- [x] Ritmo do passe: XP por dia para terminar a tempo, e se o ritmo atual basta. XP por nível já está em `Pass.levels`.

## 2. Mira

- [x] Editor (Arsenal > Mira, `ui/crosshair.js`) com prévia ao vivo: cor (8 do jogo ou qualquer uma), contorno, ponto central, linhas internas e externas, ADS e sniper.
- [x] Código do jogo (`0;P;c;5;h;0;…`): gerar, colar e copiar. Funciona sempre, sem API: no jogo, Configurações > Mira > Importar código.
- [x] Miras guardadas no celular, com nome (`Settings.crosshairs`). [ ] As do próprio jogo, se a sondagem permitir ler.
- [ ] Conferir no jogo um código feito no app (principal, ADS e sniper): o formato veio de outro projeto.
- [x] Enviar direto para a conta, com a cor da mira e a do contorno (que o código não leva). O token da web recebe 403; o pedido como
      `client_id=riot-client`, com os mesmos cookies, recebe 200 (celular, conta 1, 26/12: a conta tinha 15 miras). Só com a permissão do dono da conta
      (`Settings.valorant.aim`). Substitui ou adiciona, abre as do jogo no editor, desfaz. [ ] Conferir no celular a gravação e, no jogo, as duas cores.
      Casos a ver com o jogo de verdade (a janela mostra quem gravou por último, o app ou o jogo): fechado; aberto no menu, com Configurações fechada
      e depois aberta (o usuário acha que o jogo busca as miras ali); com Configurações já aberta; em partida; fechar o jogo depois de enviar. O ValorantCC
      manda reiniciar o jogo. Simulados e passando: sessão antiga, conexão cortada, recusa, passe vencido, jogo gravando por cima ou com outros números,
      documento sem lista ou sem a cor do contorno, 15 miras, outra conta.

Fatos (MIT: windowsedd/ValoUtils `crosshair_code.rs`, weedeej/ValorantCC; dar crédito):
- `GET/PUT https://player-preferences-usw2.pp.sgp.pvp.net/playerPref/v3/getPreference/Ares.PlayerSettings` e `…/savePreference`
  `{"type":"Ares.PlayerSettings","data":…}`; `data` = base64 de deflate cru de um JSON.
- As miras são o texto JSON em `stringSettings[EAresStringSettingName::SavedCrosshairProfileData]` = `{currentProfile, profiles:[{profileName,
  primary, aDS, sniper, bUsePrimaryCrosshairForADS, bUseAdvancedOptions…}]}`. Contas antigas têm só `CrosshairColor` etc.
- **O documento tem todas as configurações do jogador** (teclas, sensibilidade): ler na hora, mudar só a mira, guardar cópia do que estava, somar um
  perfil novo em vez de trocar um existente, conferir depois. O jogo aberto grava por cima: precisa estar fechado, e reabrir para ver.

## 3. Punições (pedido de 25/12, vem antes da carreira)

- [x] Por conta, no VALORANT e no Início: se está impedida de jogar (fila, ranqueada, chat ou voz) ou banida, com motivo, quando acaba e contagem
      regressiva; aviso quando uma punição nova aparece e quando termina. Histórico guardado só no celular.
- [x] A punição diz a que modos se aplica: suspensão só do Premier (visto pelo usuário) não é conta impedida. Os modos são procurados dentro do
      efeito, porque o formato não está documentado; visto em 26/12: fora do Premier = `QueueRestrictionEffect(QueueIDs, RecordID, ExpireAtSeasonEnd)` + `PremierRestrictionEffect(RestrictionType,
      SeasonID, Source)`; XP = `XPMultiplierEffect(XPMultiplier)`; RR = `RankedRatingPenaltyEffect(ClientVersion, Penalty)`; aviso = `WarningEffect(WarningType,
      WarningTier, …)`. A Riot segue listando por um tempo as que já acabaram: vão para o histórico, com o nome que ela dá.
- [ ] Conta banida: o login com a permissão `ban` não diz nada (contas sem banimento). Se uma conta banida der erro de login, ver o que os
      Registros mostram.
- [ ] Ideia futura, **não fazer agora**: saber de erros e punições de outros usuários para desligar uma função para todos. Precisa de servidor,
      aviso claro e consentimento. O usuário pediu para, por enquanto, olhar só as contas do próprio app, **sem capturar registros de ninguém**.

`GET pd/restrictions/v3/penalties` = `{Penalties: [{ID, Expiry, GamesRemaining, InfractionID, IsAutomatedDetection, …Effect}], Infractions: [{ID, Name,
RatingName}]}`: o motivo é a infração do `InfractionID`; o tipo é o efeito que não for nulo (`GameBanEffect`, `QueueRestrictionEffect`,
`QueueDelayEffect`, `RankedRatingPenaltyEffect`, `PremierRestrictionEffect`, `XPMultiplierEffect`, `RiotRestrictionEffect`, `WarningEffect`). O que há
dentro de cada efeito não está documentado: guardar no registro do aparelho os nomes dos campos quando houver um. Também existe
`restrictions/v1/activeFutureInterventions` (o que vem a seguir por categoria de comportamento).
Conta banida costuma falhar já no `entitlements`/login: tratar essa resposta também.

## 4. Carreira

- [x] Resumo (vitórias, sequência, K/D/A, melhor agente e mapa), filtro por modo; estatísticas por agente, arma e mapa; tempo jogado.
- [x] Patente de cada ato, com o triângulo.
- [x] Partida: economia, duelos e lances por rodada; mortes no minimapa com o replay; quem estava em grupo (`partyId`).

`match-details` já traz tudo (`roundResults[].playerStats[].economy/damage/kills`, `plantLocation`, `playerLocations`). Mapa: `xMultiplier`,
`yMultiplier`, `xScalarToAdd`, `yScalarToAdd` do valorant-api (x e y trocados). Guardar por partida só o resumo (`Played.format` diz o que foi guardado): o detalhe tem ~1 MB. Tudo em `Career.kt`.

## 5. Loja

- [x] Histórico dos acessórios; busca e contagem nas lojas antigas; valor por arma.
- [x] Compartilhar como imagem (o Android fotografa o cartão: `Native.share`; a mídia da Riot não deixa usar canvas): loja, partida, patente e arsenal.
- [ ] Total gasto: só existe na página de compras da Riot (login próprio). Deixado para o fim, se o usuário ainda quiser.

## 6. Fora do app

- [x] Widgets (`Widgets.kt`): loja, patente com a última partida, passe com saldo; ⇄ troca a conta. Botão rápido (loja) e atalhos do ícone (uma
      conta cada). Falta ver no celular. Mercado Noturno não tem widget próprio.
- [x] Correio do jogo (na Carreira, e no topo se houver mensagem nova): `https://{cluster}.pp.sgp.pvp.net/mailbox/v1/{puuid}/product/valorant`, apagar com `DELETE …/mail/{id}`.
- [x] Passe de evento (contratos do valorant-api com `relationType` = `Event`, datas em `/events`), embaixo do passe do ato. Em 26/12 não havia nenhum ativo.

## 7. Arsenal

- [x] Sortear por raridade; ver itens que a conta não tem (toque = desejar); spray escolhido se mexe.

## 8. Consulta

- [x] Agentes (habilidades), mapas (com os nomes dos lugares), armas (dano por distância), patentes: em Itens. Ranking da região e perfil de quem
      não esconde o nome: em Carreira. Sem falas (são de terceiros) e sem notícias (o site da Riot já faz isso).

## 9. Partida ao vivo (conexão constante, gasta bateria: só enquanto ligado pelo usuário)

- [x] (`Live.kt`; falta ver com o jogo aberto) Grupo e fila: `parties/v1/players/{puuid}` → `parties/{id}`; fila, código, privacidade, pronto, tempo de fila, jogo personalizado.
- [x] Seleção e partida: `pregame/v1`, `core-game/v1`; patentes da sala, lado, servidor, quem usa uma skin da lista de desejos.
- [x] Avisos de partida encontrada e encerrada; conjunto por mapa (vestido quando a seleção começa).

Servidor: `https://glz-{região}-1.{shard}.a.pvp.net`. Punição por excesso de consultas: no máximo uma a cada poucos segundos.

## 10. Amigos

- [x] (`Chat.kt`; no celular em 26/12: conecta nas 6 contas com o login da web, lista e estados certos; falta conferir uma conversa e o "visto em") XMPP: quem está online e em quê, mensagens, pedidos, convites, aviso de
      amigo online. Conectado, a conta aparece online: a tela avisa. Placar da partida ao vivo vem da presença da própria conta.
