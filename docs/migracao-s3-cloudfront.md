# Guia Manual AWS — Amazon S3 para Uploads da API e S3 + CloudFront Único para o Catálogo Angular

Este documento descreve a configuração manual na AWS para:

1. **Migrar o armazenamento de uploads do `brindes-manager-api`** de Cloudflare R2 para **Amazon S3** em um bucket **100% privado** (mantendo **disco local** no desenvolvimento).
2. **Publicar o frontend `brindes-catalogo-web`** em um **bucket S3 separado**, servido por **uma única distribuição Amazon CloudFront**, com suporte a **multiempresa**, **links diretos de SPA** (ex.: `/produto/2036`) e encaminhamento de `/api/*` para a API.

> Todos os nomes de buckets, domínios, ARNs, IDs de distribuição e chaves abaixo são **fictícios**. Nunca versione credenciais reais.

---

## 1. Visão Geral da Arquitetura (1 Distribuição CloudFront + 2 Buckets S3 Privados)

- **Bucket S3 de Uploads (API)** — ex.: `brindes-uploads-exemplo`
  - Armazena imagens enviadas pela API (`companies/{companyId}/{yyyy}/{MM}/{uuid}.{ext}`): fotos próprias de produtos/variações, banners, logos de empresas, logos e prévias de orçamentos.
  - **Não** armazena imagens externas da XBZ (as URLs externas da XBZ permanecem intactas).
  - Permanece **100% privado** (*Block Public Access* ativado, **sem** Bucket Policy pública e **sem** distribuição CloudFront própria).
  - Somente a API acessa o bucket via IAM (`s3:PutObject`, `s3:GetObject`, `s3:DeleteObject`).
  - A API lê e entrega objetos gerenciados diretamente do S3 via AWS SDK (`S3ObjectStorageClient.readManagedObjectByKey`), atendendo:
    - Editor Canvas público (`/api/public/catalog/variant-photo/{variantId}`) e interno (`/api/images/variant-photo/{variantId}`) sem *tainting* de CORS;
    - Imagens gerenciadas autenticadas (`/api/images/managed-content?url=...`) e geração de PDFs (`OrderPdfService`);
    - URL pública de entrega configurada em `APP_STORAGE_S3_PUBLIC_URL` apontando para a própria API (ex.: `https://api.exemplo.com.br/api/public/storage`).
- **Bucket S3 do Catálogo Frontend (separado)** — ex.: `brindes-catalogo-web-exemplo`
  - Armazena exclusivamente o build estático de produção do `brindes-catalogo-web` (`dist/brindes-catalogo-web/browser`).
  - Permanece com *Block Public Access* **ativado** e é servido pela **única distribuição CloudFront** via **OAC (Origin Access Control)**.
- **Distribuição CloudFront Única (Catálogo)**
  - **Origin 1 (`Default (*)`)**: bucket S3 `brindes-catalogo-web-exemplo` (OAC) + **CloudFront Function** para links diretos SPA (`/produto/2036`).
  - **Origin 2 (`/api/*`)**: domínio da API (ex.: `api.exemplo.com.br`), com `CachingDisabled` e `AllViewerExceptHostHeader`.
- **Desenvolvimento local**
  - O perfil Spring `local` (`application-local.properties`) fixa `app.storage.provider=local`, gravando uploads em `./storage/images` e servindo-os em `http://localhost:8080/api/public/storage/**` sem exigir credenciais AWS.

---

## 2. Multiempresa no CloudFront sem Encaminhar o `Host` Original

Quando o CloudFront encaminha `/api/*` para a origem da API com a política **`AllViewerExceptHostHeader`**, o cabeçalho HTTP `Host` recebido pela API passa a ser o domínio da origem (ex.: `api.exemplo.com.br`), e **não** o domínio público da loja acessada pelo cliente (ex.: `loja-a.exemplo.com.br` ou `loja-b.exemplo.com.br`). Isso é desejável para manter TLS/SNI e roteamento no Nginx funcionando corretamente.

A identificação da loja multiempresa continua funcionando porque:

1. **No `brindes-catalogo-web`**:
   - Todas as chamadas XHR (`PublicCatalogService` e `QuoteCartService`: `/api/public/catalog/home`, `/products`, `/products/{id}`, `POST /quotes`) enviam automaticamente o cabeçalho customizado `X-Catalog-Domain: window.location.hostname`.
   - As chamadas diretas de mídia/Canvas (`public-logo-editor.ts`, `product-detail.ts` e logo legado) enviam o domínio na query string `?domain=<hostname>` (ex.: `/api/public/catalog/variant-photo/123?domain=loja-a.exemplo.com.br`).
2. **Na `brindes-manager-api` (`PublicCatalogController.resolveDomain`)**:
   - A resolução do domínio segue estritamente esta ordem de precedência:
     1. Cabeçalho `X-Catalog-Domain`
     2. Parâmetro de query `?domain=`
     3. Cabeçalho `X-Forwarded-Host`
     4. Cabeçalho `Host` (apenas fallback)
3. **No CloudFront (`/api/*`)**:
   - A política **`AllViewerExceptHostHeader`** encaminha integralmente cabeçalhos customizados (`X-Catalog-Domain`) e todas as query strings (`?domain=...`), além do corpo `multipart/form-data` dos orçamentos.
   - Assim, basta cadastrar todos os domínios de loja como *Alternate domain names (CNAMEs)* na mesma distribuição CloudFront (com certificado ACM em `us-east-1` cobrindo os domínios) e cadastrar o respectivo `public_domain` de cada empresa no sistema: a API isola completamente `loja-a` e `loja-b` sem depender do `Host` original.

---

## 3. Arquivos Privados (Logos e Prévias de Orçamento)

- **No nível da AWS**: o bucket S3 de uploads (`brindes-uploads-exemplo`) permanece **100% privado** (*Block Public Access* ativado, sem Bucket Policy pública e sem CloudFront apontando para ele). Nenhum usuário externo consegue acessar o bucket diretamente.
- **Isolamento de chaves e bloqueio na rota pública**:
  - Logos e prévias de orçamentos/pedidos são gravados sob `companies/{companyId}/private/{yyyy}/{MM}/{uuid}.{ext}` (via `uploadPrivate` no envio de orçamentos públicos e via `POST /api/images/upload?scope=private` no editor de pedidos).
  - A rota pública `GET /api/public/storage/**` continua servindo fotos públicas do catálogo, banners e logo da empresa, mas **bloqueia com `403 Forbidden`** qualquer chave privada (`/private/`) ou imagem vinculada apenas a `store_quotes`/`order_items`.
- **Acesso autenticado com permissão da empresa**:
  - `GET /api/images/managed-content?url=...` e `GET /api/images/variant-photo/{variantId}` exigem autenticação JWT e validam `company_id` em `stored_images` (usuários autorizados da empresa acessam com `200 OK`; acesso sem login retorna `401 Unauthorized`; acesso por outra empresa retorna `404 Not Found`).
  - As telas de **Orçamentos** (`quote-list`) e **Pedidos** (`order-form`) no `brindes-manager-web` carregam miniaturas e abrem links de logos/prévias exclusivamente via `/api/images/managed-content` autenticado.
  - A geração de PDF (`OrderPdfService`) e o editor Canvas continuam lendo os objetos diretamente do S3 (via IAM) ou disco local, sem dependência de URL pública.

---

## 4. Dependência Transitória do Cloudflare R2 no Ambiente Compartilhado

Foi identificada dependência ativa do Cloudflare R2 em `docker-compose.dev.yml` (usado pelo deploy automático na EC2 via `.github/workflows/deploy-dev.yml`).

- Enquanto o `.env` da EC2 (ou qualquer outro ambiente compartilhado) não for atualizado para Amazon S3, o `S3ObjectStorageClient` mantém **compatibilidade transitória** com `R2_*` quando `APP_STORAGE_PROVIDER=auto` (padrão).
- **S3 começa vazio (sem migração de dados do R2)**:
  - Os arquivos e fotos atualmente no R2 são dados descartáveis de desenvolvimento.
  - **Não** execute cópia de arquivos do R2 para o S3, sincronização entre buckets nem atualização em massa de URLs antigas no banco de dados.
  - As **URLs externas das fotos da XBZ** permanecem exatamente como estão.
- **Ordem segura para virada em DEV/EC2**:
  1. Provisionar na AWS o bucket privado de uploads (vazio) e a política IAM (seções 5 e 6).
  2. Atualizar o `.env` da EC2 com `APP_STORAGE_PROVIDER=s3` e `APP_STORAGE_S3_*` (seção 8).
  3. Validar o fluxo realizando **novos uploads de teste** (foto de produto/variação, logo da empresa, banner, editor Canvas, orçamento com logo/prévia, geração de PDF e exclusão segura).
  4. Somente após validar a virada em todos os ambientes compartilhados, remover as variáveis `R2_*` do `.env` da EC2 e abrir tarefa dedicada para retirar o fallback legado `r2` do código.

---

## 5. Passo a Passo — Bucket S3 Privado de Uploads (API)

1. No console da AWS, abra **S3 → Create bucket**.
2. Preencha:
   - **Bucket name**: `brindes-uploads-exemplo` (nome global único).
   - **AWS Region**: ex.: `sa-east-1` (São Paulo).
   - **Object Ownership**: `ACLs disabled (recommended)` — a API não envia cabeçalhos de ACL no `PutObject`.
   - **Block Public Access**: manter **Block all public access** ativado.
   - **Default encryption**: `SSE-S3` (padrão).
3. **Não** crie Bucket Policy pública nem distribuição CloudFront para este bucket: o acesso ocorre exclusivamente via IAM da API.

---

## 6. Passo a Passo — IAM de Privilégio Mínimo para a API

Crie uma política IAM dedicada exclusivamente ao bucket de **uploads** (nunca conceda permissão de escrita no bucket do frontend para a API):

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "BrindesApiUploadsBucketAccess",
      "Effect": "Allow",
      "Action": [
        "s3:PutObject",
        "s3:DeleteObject",
        "s3:GetObject"
      ],
      "Resource": "arn:aws:s3:::brindes-uploads-exemplo/companies/*"
    }
  ]
}
```

### Opção A (Recomendada na EC2): IAM Role / Instance Profile

1. Crie uma **IAM Role** para EC2 anexando a política acima.
2. Associe a Role à instância EC2 em **EC2 → Actions → Security → Modify IAM role**.
3. Deixe `APP_STORAGE_S3_ACCESS_KEY_ID` e `APP_STORAGE_S3_SECRET_ACCESS_KEY` **vazios** no `.env`: a API usará automaticamente o `DefaultCredentialsProvider` do AWS SDK v2.

### Opção B (Alternativa): Usuário IAM dedicado com Access Key

1. Crie um usuário IAM (ex.: `brindes-api-s3-uploads`) sem acesso ao console e anexe a política acima.
2. Gere uma Access Key e informe `APP_STORAGE_S3_ACCESS_KEY_ID` e `APP_STORAGE_S3_SECRET_ACCESS_KEY` exclusivamente no `.env` do servidor (fora do Git).

---

## 7. Passo a Passo — Bucket S3 e Distribuição CloudFront Única do Catálogo (`brindes-catalogo-web`)

### 7.1 Criar bucket separado para o frontend

1. Abra **S3 → Create bucket**.
2. Preencha:
   - **Bucket name**: `brindes-catalogo-web-exemplo` (separado do bucket de uploads).
   - **AWS Region**: `sa-east-1`.
   - **Object Ownership**: `ACLs disabled (recommended)`.
   - **Block Public Access**: manter **Block all public access** ativado.

### 7.2 Criar a distribuição CloudFront única (2 Origins: S3 Frontend + API)

1. **Origin 1 — S3 Frontend (`brindes-catalogo-web-exemplo`)**:
   - **Origin access**: `Origin access control settings (recommended)` → criar OAC e aplicar a Bucket Policy gerada pelo CloudFront no bucket `brindes-catalogo-web-exemplo`.
   - **Default root object**: `index.html`.
   - **Alternate domain names (CNAMEs)**: domínios públicos das lojas (ex.: `loja-a.exemplo.com.br`, `loja-b.exemplo.com.br`) com certificado ACM em `us-east-1`.
2. **Origin 2 — Backend API** (ex.: `api.exemplo.com.br`, HTTPS only):
   - Crie um **Behavior** com Path Pattern `/api/*`:
     - **Origin**: `api.exemplo.com.br`
     - **Viewer protocol policy**: `Redirect HTTP to HTTPS`
     - **Allowed HTTP methods**: `GET, HEAD, OPTIONS, PUT, POST, PATCH, DELETE`
     - **Cache policy**: `CachingDisabled`
     - **Origin request policy**: `AllViewerExceptHostHeader` (encaminha `X-Catalog-Domain`, query strings `?domain=...` e corpo multipart de `/api/public/catalog/quotes`).

### 7.3 Configurar links diretos SPA (ex.: `/produto/2036`) sem quebrar `/api/*`

> **Atenção:** não utilize *Custom Error Responses* globais (`403`/`404` → `200 /index.html`) nessa distribuição, pois isso mascararia respostas `403`/`404` reais do behavior `/api/*`.

Crie uma **CloudFront Function (Viewer Request)** e associe-a **exclusivamente ao Behavior padrão (`Default (*)`)** que aponta para o bucket S3 do frontend:

```javascript
function handler(event) {
  var request = event.request;
  var uri = request.uri;

  // Mantém arquivos estáticos com extensão (ex.: .js, .css, .png, .ico, .svg, .webp, .json)
  if (uri.includes('.')) {
    return request;
  }

  // Reescreve rotas Angular (ex.: /, /produtos, /categoria/12, /produto/2036, /meu-orcamento)
  request.uri = '/index.html';
  return request;
}
```

Passos no console:
1. Acesse **CloudFront → Functions → Create function** (Runtime `cloudfront-js-2.0`, ex.: `brindes-catalogo-spa-rewrite`).
2. Cole o código acima, salve e clique em **Publish**.
3. Em **Associated distributions**, associe a função ao evento **Viewer request** do behavior **Default (`*`)** da distribuição do catálogo.

---

## 8. Exemplo de `.env` para a API (valores fictícios)

No ambiente publicado (ex.: `/home/ubuntu/apps/brindes-manager-api/.env` na EC2):

```dotenv
# Armazenamento de uploads via Amazon S3 (bucket 100% privado acessado via IAM pela API)
APP_STORAGE_PROVIDER=s3
APP_STORAGE_S3_BUCKET=brindes-uploads-exemplo
APP_STORAGE_S3_REGION=sa-east-1
APP_STORAGE_S3_PUBLIC_URL=https://api.exemplo.com.br/api/public/storage
APP_STORAGE_GLOBAL_LIMIT_BYTES=5368709120

# Deixe vazio se a EC2 estiver usando IAM Role / Instance Profile (recomendado):
APP_STORAGE_S3_ACCESS_KEY_ID=
APP_STORAGE_S3_SECRET_ACCESS_KEY=

# Deixe vazio no Amazon S3 padrao (usar apenas para endpoints S3-compatible customizados):
APP_STORAGE_S3_ENDPOINT=
```

Se a EC2 não usar IAM Role, preencha as chaves do usuário IAM dedicado (valores fictícios abaixo):

```dotenv
APP_STORAGE_S3_ACCESS_KEY_ID=AKIAEXEMPLOFICTICIO00
APP_STORAGE_S3_SECRET_ACCESS_KEY=segredo-ficticio-substituir-no-servidor
```

---

## 9. Build e Publicação Manual do Catálogo Angular

1. Gere o build de produção em `brindes-catalogo-web`:

```bash
cd brindes-catalogo-web
npm ci
npm run build
```

2. O diretório gerado para publicação é:

```text
brindes-catalogo-web/dist/brindes-catalogo-web/browser
```

3. Publique no bucket S3 do catálogo aplicando cache longo para assets com hash e `no-cache` para `index.html`:

```bash
# 1. Envia assets versionados com cache longo
aws s3 sync dist/brindes-catalogo-web/browser s3://brindes-catalogo-web-exemplo \
  --delete \
  --exclude "index.html" \
  --cache-control "public, max-age=31536000, immutable"

# 2. Envia index.html sem cache persistente para refletir novos deploys imediatamente
aws s3 cp dist/brindes-catalogo-web/browser/index.html s3://brindes-catalogo-web-exemplo/index.html \
  --cache-control "no-cache, no-store, must-revalidate" \
  --content-type "text/html; charset=utf-8"

# 3. Invalida o cache do index.html na distribuição CloudFront única
aws cloudfront create-invalidation \
  --distribution-id EXEMPLOCATALOGO01 \
  --paths "/index.html" "/"
```

4. Validação pós-publicação:
   - Acessar duas lojas distintas (ex.: `https://loja-a.exemplo.com.br` e `https://loja-b.exemplo.com.br`) confirmando isolamento de empresa, catálogo e fotos via `X-Catalog-Domain` / `?domain=`.
   - Recarregar diretamente uma URL profunda como `https://loja-a.exemplo.com.br/produto/2036` (deve retornar HTTP `200` e renderizar o produto).
   - Testar personalização no editor Canvas (`/api/public/catalog/variant-photo/{variantId}?domain=...`) e envio de orçamento com logo/prévia.
