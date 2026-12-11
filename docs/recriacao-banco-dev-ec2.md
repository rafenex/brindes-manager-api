# Recriação do banco DEV na EC2

Procedimento para uma janela aprovada. O alvo é somente o banco definido em `DB_NAME` para o serviço `api` do Compose em `/home/ubuntu/apps/brindes-manager-api`, no PostgreSQL do serviço `postgres`. Os workflows Deploy DEV são independentes. Planejar a janela antes do merge e validar primeiro a API, depois liberar o frontend.

## Antes da janela

- Confirmar host DEV, diretório, volume, banco, proprietário, locale e permissões reais. Identificar outros consumidores do banco e registrar o SHA implantado e a imagem da API para rollback. Preservar o arquivo de configuração e a chave `APP_XBZ_ENCRYPTION_KEY` em armazenamento protegido. A chave continua necessária para decifrar dados em uma restauração integral.
- Confirmar que não há lotes ativos, itens em execução ou locks válidos de publicação. Bloquear novas operações comerciais e consultas automáticas, inclusive Gmail e XBZ, durante a janela.
- Exportar do banco que contém os vínculos de referência, por empresa e loja, os produtos e variações com referências originais, origem, chaves do fornecedor, SKUs externos, IDs externos, URL, estado, preços e identificadores de categoria e imagens. Incluir `loja_publications`, `loja_publication_variants`, `loja_publication_categories` e `loja_publication_images`, além das referências dos itens importados via `loja_integrada_id`. Se os vínculos estiverem em outra instalação, fazer a exportação protegida de lá antes da janela. Manter os dados fora do Git.

## Backup e troca do banco

1. Parar somente a API e demais clientes desse banco. Manter o serviço PostgreSQL e seu volume. Usar uma sessão restrita, sem `set -x`, com `umask 077`. Preencher `db`, `db_user` e `backup` com os valores confirmados e um arquivo em diretório protegido fora do checkout.
2. Gerar e conferir o arquivo de backup. Copiá-lo para armazenamento criptografado e testar uma restauração completa em banco isolado, com `pg_restore --exit-on-error`. Conferir contagens de tabelas críticas e integridade contra a origem.

   ```bash
   docker compose -f docker-compose.dev.yml stop api
   docker compose -f docker-compose.dev.yml exec -T postgres \
     pg_dump -Fc -U "$db_user" -d "$db" > "$backup"
   docker compose -f docker-compose.dev.yml exec -T postgres \
     pg_restore --list < "$backup" > "$backup.list"
   sha256sum "$backup"
   ```

   Interromper se qualquer comando, o teste de restauração ou a conferência falhar. [pg_dump](https://www.postgresql.org/docs/16/app-pgdump.html) · [pg_restore](https://www.postgresql.org/docs/16/app-pgrestore.html)

3. Em conexão administrativa ao banco de manutenção `postgres`, confirmar novamente o nome do banco alvo. Renomear **apenas** esse banco para um nome de retenção único previamente aprovado, usando identificadores SQL corretamente escapados. Criar um banco vazio com o nome original, o mesmo proprietário e as mesmas definições de acesso e locale. Conservar o banco anterior para rollback. Nenhum volume, role ou outro banco deve ser removido.
4. Subir a versão aprovada da API pela janela de deploy. Conferir no log a aplicação das migrações V1–V42 e consultar `flyway_schema_history`, exigindo V42 com sucesso e nenhuma migração com falha. O Hibernate usa `ddl-auto=validate`. Validar também a autenticação e o cadastro da empresa. O Flyway recria o esquema, enquanto empresas, usuários, credenciais e dados comerciais requerem cadastro ou recuperação aprovada.
5. Em caso de falha, bloquear acesso, parar a API, reservar o banco novo com outro nome e devolver ao banco retido o nome original. Retomar a imagem anterior com a configuração preservada. Se o banco retido estiver indisponível, restaurar o dump no alvo confirmado. Revalidar API e frontend antes de liberar a operação.

## Recuperação de vínculos da Loja Integrada

1. Reconfigurar as integrações somente na empresa correta, mantendo consultas automáticas desligadas durante a recuperação. Reconstruir o catálogo e recuperar preços de venda e atributos comerciais da fonte aprovada. Usar chaves estáveis da empresa, produto e variação para obter os novos IDs locais. IDs internos antigos podem mudar.
2. Preparar uma prévia por loja com correspondências únicas e pendências. Confirmar por consultas somente de leitura os IDs, SKU exato com a normalização existente, tipo, estado e relação da variação com o pai, além de categoria e imagem onde houver vínculo. Respeitar o limite compartilhado de 60 requisições por minuto e HTTP 429. Separar colisões, alterações de grade e produtos sem correspondência segura para revisão humana.
3. Após aprovar a prévia, gravar apenas os vínculos locais numa transação, com as chaves locais novas, os IDs externos confirmados e o estado correspondente. Preservar os IDs e URLs da loja. Validar unicidade, tenant e integridade referencial. Não reaproveitar locks, filas ou checkpoints em andamento sem reconciliação.
4. Comparar os totais com o inventário original e verificar uma amostra de pais, variações, imagens e produtos retirados. Manter ações de escrita externas bloqueadas até a conferência. Não usar publicação em lote para reconstruir vínculos. O serviço trata um SKU externo já existente sem vínculo confiável como conflito, e a importação de um produto externo no catálogo não religará automaticamente seu registro XBZ ou manual.
5. Antes de habilitar a consulta Gmail, decidir se o histórico de deduplicação será recuperado ou se a operação começará com um corte operacional aprovado. Um banco vazio perde os IDs de mensagens processadas e pode importar novamente solicitações anteriores à janela.

## OAuth do Gmail na EC2

O domínio DEV é `https://manager.dvrbrindes.com.br`. O Nginx da EC2 serve o frontend e encaminha `/api/` à API. O Compose DEV habilita o reconhecimento de `X-Forwarded-Proto` para o cookie OAuth receber `Secure` quando o Nginx encaminhar o esquema HTTPS. A porta da API continua publicada apenas em loopback.

| Configuração no ambiente do contêiner da API | Valor |
| --- | --- |
| `APP_GMAIL_CALLBACK_URI` | `https://manager.dvrbrindes.com.br/api/integrations/gmail/oauth/callback` |
| `APP_GMAIL_UI_URL` | `https://manager.dvrbrindes.com.br/integrations` |
| `APP_GMAIL_AUTO_SYNC_ENABLED` | `false` durante a janela. Habilitar apenas após revisar a deduplicação e ativar a consulta automática para a empresa desejada. |
| `APP_XBZ_ENCRYPTION_KEY` | Chave de criptografia já utilizada na instalação, mantida no ambiente protegido. |

Registrar a URI de callback exata no cliente OAuth Web do Google Cloud, incluindo HTTPS e caminho. Configurar Client ID e Client Secret pelo card Gmail da empresa. O escopo continua `gmail.readonly`. O Compose DEV repassa as três variáveis Gmail ao serviço `api`, com os valores DEV da tabela como padrão e possibilidade de sobrescrita pelo ambiente. Os workflows existentes atualizam o contêiner da API e os arquivos estáticos do frontend. A configuração HTTPS e os certificados administrados pelo Nginx e pelo Certbot na EC2 ficam fora dessa atualização. O arquivo HTTP em `infra/nginx` é uma referência e não deve ser copiado sobre a configuração ativa. Após a janela, conferir que a autorização usa o callback DEV e retorna a `/integrations` no mesmo domínio. [OAuth para aplicações web](https://developers.google.com/identity/protocols/oauth2/web-server)
