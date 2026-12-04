# Catálogo XBZ

A funcionalidade 014 usa a configuração, as credenciais e a cota da 013. O Flyway aplica a V18 para criar as tabelas do catálogo. A sincronização manual faz uma única chamada à XBZ e publica os dados em uma transação com lotes de até 500 registros.

- `POST /api/suppliers/{id}/xbz/catalog/sync` sincroniza para a empresa do administrador.
- `GET /api/xbz/catalog` consulta o PostgreSQL, com busca e paginação. Retorna `sourcePrice` da empresa para cada variação, quando disponível. Esse campo representa o último `PrecoVenda` armazenado e é apresentado como preço de origem.
- O estoque original é preservado com sinal. A consulta apresenta zero unidades para um valor negativo confirmado na carga atual. Uma variação omitida sem comprovação de completude permanece consultável com estoque desconhecido.
- Após atualizar a API, reinicie a JVM para que a consulta passe a incluir `sourcePrice`. Os valores já persistidos ficam disponíveis sem sincronizar novamente.

A XBZ só é consultada pela sincronização manual ou pelo agendamento fora do perfil `local`, quando habilitado. Consultas de configuração, catálogos e avisos usam os dados locais. A listagem do catálogo, os detalhes das variações e a seleção de produtos em pedidos exibem imagens com `loading="lazy"`, usando as URLs do catálogo já armazenado. A prévia do editor é acionada pelo usuário.

A Loja Integrada só recebe uma chamada mediante o diagnóstico administrativo `POST /api/integrations/loja-integrada/test`. Ele faz um `GET /v1/produto` e descarta o conteúdo. Consultar ou salvar a configuração não dispara esse diagnóstico.

Os dois clientes desabilitam redirecionamentos e exigem as opções de JVM `-Djdk.httpclient.disableRetryConnect=true` e `-Djdk.httpclient.redirects.retrylimit=1` antes de enviar. Maven, Docker e a configuração de execução do projeto já definem essas opções.

## Timeout e diagnóstico

`APP_XBZ_CATALOG_TIMEOUT_SECONDS` configura o prazo da sincronização em segundos, com padrão de 60 para execução local e Docker. O timeout de estabelecimento de uma nova conexão é de 5 segundos. A concessão da sincronização acrescenta 120 segundos para publicação e 30 segundos de margem.

Os logs com prefixo `XBZ operation=` registram etapa, status HTTP, tempo até os cabeçalhos, duração de leitura e processamento, bytes lidos e registros encontrados. Em falhas, registram somente os nomes das classes da exceção e da causa, quando disponíveis. A reserva da cota local é confirmada antes do envio e permanece em caso de erro. A operação realiza uma única tentativa.

## Validação

A validação manual do usuário, em 1º de dezembro de 2026, confirmou a importação de 3.682 produtos e a consulta de imagens, variações, estoques e preços de origem. A suíte Maven usa PostgreSQL de teste, dados fictícios e um simulador HTTPS para os testes que exercitam a integração.
