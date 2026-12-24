# Configuração Nginx na EC2

Este diretório versiona os virtual hosts do Nginx para a EC2:

- `brindes-manager-dev.conf`: configuração existente do painel `manager.dvrbrindes.com.br` (preservada sem alterações).
- `api.dvrbrindes.com.br.conf`: virtual host dedicado à API pública e privada (`api.dvrbrindes.com.br`), encaminhando `/api/` para `http://127.0.0.1:8080` (com `client_max_body_size 20M` para suportar uploads multipart de imagens/orçamentos e retorno `404` fora de `/api/`).
- `dvrbrindes.com.br.conf`: virtual host HTTP separado para o domínio apex `dvrbrindes.com.br`, redirecionando permanentemente (`301`) para `https://www.dvrbrindes.com.br$request_uri`.
- `suzanbrindes.com.br.conf`: virtual host HTTP separado para o domínio apex `suzanbrindes.com.br`, redirecionando permanentemente (`301`) para `https://www.suzanbrindes.com.br$request_uri`.

> **Pré-requisito de DNS:** antes de emitir o certificado HTTPS, garanta que os registros `A` de `api.dvrbrindes.com.br`, `dvrbrindes.com.br` e `suzanbrindes.com.br` apontem para o IP público da EC2 e que as portas `80` e `443` estejam liberadas no Security Group.

## Instalação de `api.dvrbrindes.com.br` na EC2 (sem alterar `manager.dvrbrindes.com.br`)

1. Copie o arquivo versionado para `sites-available` e habilite o link simbólico em `sites-enabled`:

```bash
sudo cp /home/ubuntu/apps/brindes-manager-api/infra/nginx/api.dvrbrindes.com.br.conf \
  /etc/nginx/sites-available/api.dvrbrindes.com.br.conf

sudo ln -sf /etc/nginx/sites-available/api.dvrbrindes.com.br.conf \
  /etc/nginx/sites-enabled/api.dvrbrindes.com.br.conf
```

2. Valide a sintaxe de toda a configuração do Nginx (incluindo o site existente `manager.dvrbrindes.com.br`):

```bash
sudo nginx -t
```

3. Recarregue o Nginx somente se o `nginx -t` retornar sucesso:

```bash
sudo systemctl reload nginx
```

## Emissão do certificado HTTPS (Let's Encrypt / Certbot)

1. Emita e configure o certificado TLS para `api.dvrbrindes.com.br` (o Certbot ajustará apenas o bloco `server_name api.dvrbrindes.com.br`, preservando `manager.dvrbrindes.com.br`):

```bash
sudo certbot --nginx -d api.dvrbrindes.com.br
```

2. Revalide o Nginx e teste a renovação automática em modo simulação:

```bash
sudo nginx -t
sudo systemctl reload nginx
sudo certbot renew --dry-run
```

3. Validação rápida após a emissão:

```bash
curl -I https://api.dvrbrindes.com.br/api/public/catalog/home
curl -I https://api.dvrbrindes.com.br/
```

- `/api/...` deve ser encaminhado para a API em `127.0.0.1:8080` (sem erro `502`/`503`).
- `/` deve retornar `404 Not Found`.

## Instalação de `dvrbrindes.com.br` na EC2 (sem alterar `manager.dvrbrindes.com.br` nem `api.dvrbrindes.com.br`)

O redirecionamento `301` é declarado dentro de `location /` para que o desafio HTTP-01 do Certbot (`/.well-known/acme-challenge/`) continue funcionando tanto na emissão inicial quanto nas renovações automáticas.

1. Copie o arquivo versionado para `sites-available` e habilite o link simbólico em `sites-enabled`:

```bash
sudo cp /home/ubuntu/apps/brindes-manager-api/infra/nginx/dvrbrindes.com.br.conf \
  /etc/nginx/sites-available/dvrbrindes.com.br.conf

sudo ln -sf /etc/nginx/sites-available/dvrbrindes.com.br.conf \
  /etc/nginx/sites-enabled/dvrbrindes.com.br.conf
```

2. Valide a sintaxe de toda a configuração do Nginx (incluindo `manager.dvrbrindes.com.br` e `api.dvrbrindes.com.br`):

```bash
sudo nginx -t
```

3. Recarregue o Nginx somente se o `nginx -t` retornar sucesso:

```bash
sudo systemctl reload nginx
```

4. Validação rápida em HTTP (antes da emissão do HTTPS):

```bash
curl -I http://dvrbrindes.com.br/
curl -I http://dvrbrindes.com.br/produto/3713
```

- Ambas as requisições devem retornar `HTTP/1.1 301 Moved Permanently` com cabeçalho `Location: https://www.dvrbrindes.com.br/...` preservando caminho e query string (`$request_uri`).

## Emissão posterior do certificado HTTPS para `dvrbrindes.com.br` (Let's Encrypt / Certbot)

1. Com o registro `A` de `dvrbrindes.com.br` apontando para o IP público da EC2, emita e configure o certificado TLS (use `--no-redirect` para evitar um salto intermediário `http://dvrbrindes.com.br` → `https://dvrbrindes.com.br` → `https://www.dvrbrindes.com.br`, mantendo o `301` direto tanto em HTTP quanto em HTTPS):

```bash
sudo certbot --nginx --no-redirect -d dvrbrindes.com.br
```

> O Certbot ajustará apenas o bloco `server_name dvrbrindes.com.br`, preservando `manager.dvrbrindes.com.br` e `api.dvrbrindes.com.br`.

2. Revalide o Nginx e teste a renovação automática em modo simulação:

```bash
sudo nginx -t
sudo systemctl reload nginx
sudo certbot renew --dry-run
```

3. Validação rápida após a emissão do HTTPS:

```bash
curl -I http://dvrbrindes.com.br/
curl -I https://dvrbrindes.com.br/
curl -I https://dvrbrindes.com.br/produto/3713
```

- Todas as requisições acima devem retornar `301 Moved Permanently` para `https://www.dvrbrindes.com.br$request_uri` em um único salto.

## Instalação de `suzanbrindes.com.br` na EC2 (sem alterar `manager.dvrbrindes.com.br`, `api.dvrbrindes.com.br` nem `dvrbrindes.com.br`)

O redirecionamento `301` é declarado dentro de `location /` para que o desafio HTTP-01 do Certbot (`/.well-known/acme-challenge/`) continue funcionando tanto na emissão inicial quanto nas renovações automáticas.

1. Copie o arquivo versionado para `sites-available` e habilite o link simbólico em `sites-enabled`:

```bash
sudo cp /home/ubuntu/apps/brindes-manager-api/infra/nginx/suzanbrindes.com.br.conf \
  /etc/nginx/sites-available/suzanbrindes.com.br.conf

sudo ln -sf /etc/nginx/sites-available/suzanbrindes.com.br.conf \
  /etc/nginx/sites-enabled/suzanbrindes.com.br.conf
```

2. Valide a sintaxe de toda a configuração do Nginx (incluindo `manager.dvrbrindes.com.br`, `api.dvrbrindes.com.br` e `dvrbrindes.com.br`):

```bash
sudo nginx -t
```

3. Recarregue o Nginx somente se o `nginx -t` retornar sucesso:

```bash
sudo systemctl reload nginx
```

4. Validação rápida em HTTP (antes da emissão do HTTPS):

```bash
curl -I http://suzanbrindes.com.br/
curl -I http://suzanbrindes.com.br/produto/1
```

- Ambas as requisições devem retornar `HTTP/1.1 301 Moved Permanently` com cabeçalho `Location: https://www.suzanbrindes.com.br/...` preservando caminho e query string (`$request_uri`).

## Emissão do certificado HTTPS para `suzanbrindes.com.br` (Let's Encrypt / Certbot)

1. Com o registro `A` de `suzanbrindes.com.br` apontando para o IP público da EC2, emita e configure o certificado TLS (use `--no-redirect` para evitar um salto intermediário `http://suzanbrindes.com.br` → `https://suzanbrindes.com.br` → `https://www.suzanbrindes.com.br`, mantendo o `301` direto tanto em HTTP quanto em HTTPS):

```bash
sudo certbot --nginx --no-redirect -d suzanbrindes.com.br
```

> O Certbot ajustará apenas o bloco `server_name suzanbrindes.com.br`, preservando `manager.dvrbrindes.com.br`, `api.dvrbrindes.com.br` e `dvrbrindes.com.br`.

2. Revalide o Nginx e teste a renovação automática em modo simulação:

```bash
sudo nginx -t
sudo systemctl reload nginx
sudo certbot renew --dry-run
```

3. Validação rápida após a emissão do HTTPS:

```bash
curl -I http://suzanbrindes.com.br/
curl -I https://suzanbrindes.com.br/
curl -I https://suzanbrindes.com.br/produto/1
```

- Todas as requisições acima devem retornar `301 Moved Permanently` para `https://www.suzanbrindes.com.br$request_uri` em um único salto.
