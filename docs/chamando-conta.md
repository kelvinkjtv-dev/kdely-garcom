# Chamando / Conta pelo QR da mesa — plano de backend

Hoje o cliente que escaneia o QR da mesa não tem botões de
"Chamar garçom" / "Fechar conta", e não existe tabela de chamadas.
O app nativo já está pronto para consumir `table_calls`; falta:

1. **Tabela** (migration no projeto Supabase que escreve, o mesmo do
   Kdely web):

```sql
create table if not exists public.table_calls (
  id uuid primary key default gen_random_uuid(),
  restaurant_id uuid not null references public.restaurants(id),
  table_id uuid not null references public.tables(id),
  type text not null check (type in ('chamando', 'conta')),
  status text not null default 'aberto' check (status in ('aberto', 'atendido')),
  created_at timestamptz not null default now(),
  attended_at timestamptz,
  attended_by uuid
);
create index if not exists table_calls_open_idx
  on public.table_calls (restaurant_id, status, created_at);
```

2. **RLS**: equipe do restaurante lê/atualiza as chamadas do próprio
   `restaurant_id` (mesmo padrão das policies de `tables`/`orders`);
   o cliente da mesa só insere via rota pública validando o slug da
   loja + número da mesa (nunca insert anônimo direto sem validação).

3. **Cardápio da mesa**: quando a URL tem `?mesa=N`, mostrar os botões
   "Chamar garçom" e "Fechar conta" (só para mesa, nunca no delivery),
   com trava anti-spam (uma chamada aberta por tipo/mesa).

4. **App**: nada a fazer — ao existir a tabela, os filtros Chamando/
   Conta, o alerta sonoro e o botão "Atendido" aparecem sozinhos.
   Ao marcar atendido, o app faz `PATCH status='atendido'`.
