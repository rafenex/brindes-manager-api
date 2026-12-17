# Configuração Nginx na EC2

Este diretório versiona os virtual hosts do Nginx para a EC2:

- `brindes-manager-dev.conf`: configuração existente do painel `manager.dvrbrindes.com.br` (preservada sem alterações).
- `api.dvrbrindes.com.br.conf`: virtual host dedicado à API pública e privada (`api.dvrbrindes.com.br`), encaminhando `/api/` para `http://127.0.0.1:8080` (com `client_max_body_size 20M` para suportar uploads multipart de imagens/orçamentos e retorno `404` fora de `/api/`).

> **Pré-requisito de DNS:** antes de emitir o certificado HTTPS, garanta que o registro `A` de `api.dvrbrindes.com.br` aponte para o IP público da EC2 e que as portas `80` e `443` estejam liberadas no Security Group.

## Instalação na EC2 (sem alterar `manager.dvrbrindes.com.br`)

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
