# Plano: VALORANT completo, mira e avisos (depois da 2.4.0)

Pedido do usuário em 25/12/2026: **fazer tudo o que falta do Statics** (lista abaixo), mais **lista de desejos única**, **ritmo do passe** e
**criar a mira no app e mandar para o VALORANT**, como o [ValorantCC](https://github.com/weedeej/ValorantCC). As outras ideias (jogos grátis da
Steam, widget geral) ficaram de fora por escolha dele.

Como trabalhar: uma etapa por vez, na ordem. Cada uma termina com testes (`tools/dev.sh test`), capturas olhadas, commit e push no branch de
desenvolvimento, e a caixa marcada aqui com o que ficou de fora. Main só com o usuário aprovando. Compra nunca é testada; mudança em conta
real só reversível e desfeita em seguida. Continua proibido: travar ou escolher agente, sair de partida, falsificar patente/nível/presença,
revelar nome oculto, rotular jogadores ("deranker"), prever vitória. Lineups do tracker.gg, rede social/chat próprios, Wear OS e console: não.

## 0. Sondagem no autoteste (decide as etapas 2, 5, 8 e 9)

O login atual pede só `account openid`. O ValoStax diz que com ele as configurações do jogo (onde fica a mira) respondem **403**; o
RadiantConnect pede mais permissões ao mesmo cliente web. Só o celular, com a conta real, responde. Tudo aqui só lê.
- [ ] Ajustes > Autoteste mostra, por conta do VALORANT, o que cada endereço responde: configurações com o token atual e com um token de mais
      permissões (`link ban lol_region lol summoner offline_access`, sem as `riot://…`), correio, grupo (`glz`), chat (PAS), punições e ranking.

## 1. Desejos e passe

- [ ] Lista de desejos única: vale para todas as contas; o aviso diz em qual conta a skin apareceu. Junta as listas que já existem.
- [ ] Desejos também para sprays, cartões, chaveiros e títulos (loja de acessórios); um desejo some quando o item é comprado.
- [ ] Ritmo do passe: XP por dia para terminar a tempo, e se o ritmo atual basta. XP por nível já está em `Pass.levels`.

## 2. Mira

- [ ] Editor com prévia ao vivo: cor (8 do jogo ou qualquer uma), contorno, ponto central, linhas internas e externas, ADS e sniper.
- [ ] Código do jogo (`0;P;c;5;h;0;…`): gerar, colar e copiar. Funciona sempre, sem API: no jogo, Configurações > Mira > Importar código.
- [ ] Miras guardadas no celular, com nome, e as do próprio jogo se a sondagem permitir ler.
- [ ] Enviar direto para a conta, só se a sondagem der 200 (senão fica o código, com o caminho explicado).

Fatos (MIT: windowsedd/ValoUtils `crosshair_code.rs`, weedeej/ValorantCC; dar crédito):
- `GET/PUT https://player-preferences-usw2.pp.sgp.pvp.net/playerPref/v3/getPreference/Ares.PlayerSettings` e `…/savePreference`
  `{"type":"Ares.PlayerSettings","data":…}`; `data` = base64 de deflate cru de um JSON.
- As miras são o texto JSON em `stringSettings[EAresStringSettingName::SavedCrosshairProfileData]` = `{currentProfile, profiles:[{profileName,
  primary, aDS, sniper, bUsePrimaryCrosshairForADS, bUseAdvancedOptions…}]}`. Contas antigas têm só `CrosshairColor` etc.
- **O documento tem todas as configurações do jogador** (teclas, sensibilidade): ler na hora, mudar só a mira, guardar cópia do que estava, somar um
  perfil novo em vez de trocar um existente, conferir depois. O jogo aberto grava por cima: precisa estar fechado, e reabrir para ver.

## 3. Carreira

- [ ] Resumo (vitórias, sequência, K/D/A, melhor agente e mapa), filtro por modo; estatísticas por agente, arma e mapa; tempo jogado.
- [ ] Patente de cada ato, com o triângulo; punições (`restrictions/v3/penalties`).
- [ ] Partida: economia, duelos e lances por rodada; mortes no minimapa com o replay; quem estava em grupo (`partyId`).

`match-details` já traz tudo (`roundResults[].playerStats[].economy/damage/kills`, `plantLocation`, `playerLocations`). Mapa: `xMultiplier`,
`yMultiplier`, `xScalarToAdd`, `yScalarToAdd` do valorant-api (x e y trocados). Guardar por partida só o resumo: o detalhe tem ~1 MB.

## 4. Loja

- [ ] Histórico dos acessórios; busca e contagem nas lojas antigas; valor por arma.
- [ ] Compartilhar como imagem: loja, partida, patente e arsenal.
- [ ] Total gasto: só existe na página de compras da Riot (login próprio); ver se vale a pena.

## 5. Fora do app

- [ ] Widgets: loja, Mercado Noturno, patente, última partida, passe, saldo. Botão rápido (loja) e atalhos do ícone (uma conta cada).
- [ ] Correio do jogo: `https://{cluster}.pp.sgp.pvp.net/mailbox/v1/{puuid}/product/valorant`, apagar com `DELETE …/mail/{id}`.
- [ ] Passe de evento (contratos do valorant-api com `relationType` = `Event`).

## 6. Arsenal

- [ ] Sortear por raridade; ver itens que a conta não tem; sprays animados.

## 7. Consulta

- [ ] Agentes (habilidades, falas), mapas, armas, patentes; ranking (`mmr/v1/leaderboards/affinity/{região}/queue/competitive/season/{ato}`);
      perfil público de quem não esconde o nome; notícias.

## 8. Partida ao vivo (conexão constante, gasta bateria: só enquanto ligado pelo usuário)

- [ ] Grupo e fila: `parties/v1/players/{puuid}` → `parties/{id}`; fila, código, privacidade, pronto, tempo de fila, jogo personalizado.
- [ ] Seleção e partida: `pregame/v1`, `core-game/v1`; patentes da sala, lado, servidor, quem usa uma skin da lista de desejos.
- [ ] Avisos de partida encontrada e encerrada; conjunto por mapa.

Servidor: `https://glz-{região}-1.{shard}.a.pvp.net`. Punição por excesso de consultas: no máximo uma a cada poucos segundos.

## 9. Amigos

- [ ] XMPP: quem está online e em quê, mensagens, pedidos, convites, aviso de amigo online. Token pelo PAS (`…/pas/v1/service/chat`).
