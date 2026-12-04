# Credenciais das integrações no ambiente local

Configure XBZ e Loja Integrada pelos modais do menu Integrações com um administrador da empresa. As credenciais são criptografadas no banco, isoladas por empresa, em todos os perfis. O cadastro de uma empresa começa sem integrações. Salvar a primeira credencial XBZ cria o fornecedor correspondente.

Mantenha a chave estável de 32 bytes em Base64 na variável de ambiente `APP_XBZ_ENCRYPTION_KEY`. A chave protege as duas integrações e deve ser a mesma ao reiniciar a API com o mesmo banco. Use o perfil Spring `local` para manter o agendamento XBZ desabilitado.

A V30 remove a tabela auxiliar de inicialização. Os valores de credenciais que ainda estejam em um `application-local.properties` antigo são ignorados. As credenciais já armazenadas continuam disponíveis no banco.
