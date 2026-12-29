# Kdely Garçom (Android nativo)

App nativo do garçom em **Kotlin + Jetpack Compose**, mesmo padrão do
Kdely Entregador, ligado no mesmo Supabase do Kdely.

## O que tem

- **Login** com o usuário de garçom cadastrado no restaurante
  (mesmo da web: `usuario` vira `usuario@kdely.local`), sessão cifrada
  no Keystore e renovação automática.
- **Mesas** no visual do conceito aprovado (grafite, vermelho, verde
  livre, âmbar chamando, azul conta), estatísticas clicáveis como filtro, uma vez só,
  busca por número e atualização a cada 5 segundos.
- **Mesa**: Adicionar (categorias, busca, estoque, tamanhos de pizza,
  meio a meio, adicionais, quantidade e observação), staging "A enviar"
  e **Enviar para cozinha** replicando o `placeWaiterOrder` da web;
  **Conta** com subtotal, taxa de serviço de 10% e total, remover item;
  **Dividir** entre pessoas; **Transferir** para mesa livre.
- **Pedidos** em aberto e **Conta** com tema Sistema/Claro/Escuro,
  alerta sonoro e sair. Sem aba Cardápio: tocar numa mesa já abre o
  cardápio dela (com cache em disco, abre rápido e atualiza atrás).
- **Alerta sonoro** com notificação e vibração para pedido novo e para
  chamada da mesa (quando o backend de chamadas existir, ver abaixo).

## Chamando / Conta (QR da mesa)

O backend ainda não tem a tabela de chamadas. O app já procura
`table_calls` e, se ela existir, mostra os status **Chamando** e
**Conta**, alerta e permite marcar "Atendido". Sem a tabela, esses
filtros somem e o resto funciona igual. Plano e SQL em
[`docs/chamando-conta.md`](docs/chamando-conta.md).

## Configuração (secrets)

Igual ao entregador: o build lê `SUPABASE_URL` e
`SUPABASE_PUBLISHABLE_KEY` dos **secrets do GitHub** deste repositório
(Settings → Secrets and variables → Actions), com os mesmos valores do
`kdely-entregador`. Sem eles o APK compila, mas o login não funciona.
No desenvolvimento local, os mesmos nomes vão em `local.properties`.

## Build

O workflow **Testar APK do Garçom** compila o APK de teste em cada PR
e publica como artifact `kdely-garcom-debug-apk`.

## Logo

Logo verde aprovada do Garçom no ícone do app e na tela de login. Como a
publicação pelo GitHub aqui só envia texto, a imagem recortada (512x512,
sem a margem branca) fica em `app/logo/kdely_garcom_logo.jpg.b64` e a
tarefa `generateGarcomLogo` (em `app/build.gradle.kts`) decodifica o
base64 para `drawable-nodpi/kdely_garcom_logo.jpg` na compilação. Para
trocar a logo, substituir o arquivo `.b64`.
