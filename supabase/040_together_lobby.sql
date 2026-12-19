-- Flyme Music 0.4.0 方案 C：一起听大厅（公开房间列表）
-- 在 Supabase Dashboard → SQL Editor 里整份执行一次即可（可重复执行，幂等）。
-- 未执行本文件时客户端自动降级：大厅显示「还没开通」人话提示、
-- 不造假房间，私密口令/链接房间与实时一起听完全不受影响。
--
-- 客户端走 PostgREST：/rest/v1/together_rooms
--   apikey = publishable key（公开密钥，可入客户端；安全边界是本文件的 RLS，
--   绝不要把 service_role key 放进客户端）。
--   房主心跳每 20 秒 upsert 一次（人数/正在播），退出时 DELETE，
--   崩溃/断网靠 updated_at 超 90 秒过期过滤自然消失。
--
-- 信任边界：大厅行只是展示信息，任何人都能新造一行自称某房名/房主，
-- RLS 防不了「新造一行冒充」，只能防「改/删别人的行」（owner token，见下）。
-- 因此客户端大厅只展示、不授信：不 pin 公钥、不据此认房主；点房间加入走
-- 原有口令流程，加入后仍 pin 房主公钥并逐条验房主签名（TogetherHostAuth），
-- 冒充者没有真房主私钥，伪造不了真房间的同步状态，最坏是点进去连不上。

-- ---------------------------------------------------------------- 表
create table if not exists public.together_rooms (
    -- 6 位房间口令（与实时频道 topic / 官网 KV 口令同一个），主键防重复行
    code             text primary key check (code ~ '^[A-Z0-9]{6}$'),
    room_name        text not null default '' check (char_length(room_name) <= 40),
    host_name        text not null default '' check (char_length(host_name) <= 24),
    member_count     int  not null default 1 check (member_count between 1 and 999),
    now_title        text not null default '' check (char_length(now_title) <= 80),
    now_artist       text not null default '' check (char_length(now_artist) <= 80),
    is_playing       boolean not null default false,
    -- 只允许公开行进表：私密房客户端根本不写，RLS 再挡一层（见写策略）
    is_public        boolean not null default true check (is_public),
    -- 房主 owner token 的 SHA-256（明文 token 只存房主本机，见写策略）
    owner_token_hash text not null check (owner_token_hash ~ '^[0-9a-f]{64}$'),
    created_at       timestamptz not null default now(),
    -- 由触发器强制写服务端 now()，客户端传什么都会被覆盖，防伪造新鲜度
    updated_at       timestamptz not null default now()
);

-- 大厅列表查询：is_public + updated_at 新鲜度过滤 + 按最近更新排序
create index if not exists together_rooms_lobby_idx
    on public.together_rooms (updated_at desc) where is_public;

-- ------------------------------------------------- updated_at / 不可变字段触发器
create or replace function public.together_rooms_touch()
returns trigger language plpgsql as $$
begin
    new.updated_at := now();
    if tg_op = 'UPDATE' then
        -- 口令、owner、创建时间不可改（心跳只能刷展示字段）
        new.code := old.code;
        new.owner_token_hash := old.owner_token_hash;
        new.created_at := old.created_at;
    end if;
    return new;
end $$;

drop trigger if exists together_rooms_touch on public.together_rooms;
create trigger together_rooms_touch
    before insert or update on public.together_rooms
    for each row execute function public.together_rooms_touch();

-- ------------------------------------------------- owner token 校验函数
-- 房主首次发布时客户端生成随机 token（只存本机 Store），表里只存其
-- SHA-256；之后每次心跳 upsert / 退出 DELETE 都带请求头 X-Lobby-Token，
-- RLS 策略比对哈希：知道口令的人改不了、删不掉别人的大厅行
-- （与官网 KV 写令牌同一思路）。token 太短/缺失一律返回 null 不匹配。
create or replace function public.together_lobby_token_hash()
returns text language sql stable as $$
    select case
        when length(coalesce(
                 nullif(current_setting('request.headers', true), '')::jsonb
                     ->> 'x-lobby-token', '')) >= 32
        then encode(sha256(convert_to(
                 nullif(current_setting('request.headers', true), '')::jsonb
                     ->> 'x-lobby-token', 'UTF8')), 'hex')
        else null
    end
$$;

-- ---------------------------------------------------------------- RLS
alter table public.together_rooms enable row level security;

-- 公开读：未登录（anon）与已登录（authenticated）都能看大厅。
-- 过期过滤不在 RLS 里做（updated_at 超 90 秒的行仍可读），原因：
-- PostgREST upsert 冲突更新需要能「看见」冲突行，房主切后台超 90 秒
-- 回来心跳时行已过期，若 RLS 把过期行藏起来 upsert 会直接失败且
-- 再也恢复不了。过期行只是展示信息（房名/口令本就是公开的），
-- 列表查询带 updated_at 过滤、客户端再复核一遍，不会展示假房间；
-- 物理清理见文件末尾 cleanup 函数。
drop policy if exists together_rooms_read on public.together_rooms;
create policy together_rooms_read on public.together_rooms
    for select to anon, authenticated using (is_public);

-- 写（匿名/登录同一口径）：一起听目前不要求登录，房主以 anon 身份
-- 发布（publishable key）；将来若账号体系落地且要求登录开公开房，
-- 可把下面三条策略的 to 改为 authenticated 并加 owner_id = auth.uid()
-- （见文件末尾说明），客户端带用户 access_token 即可，无需改表结构逻辑。
--
-- insert：只能写公开行，且行内 owner_token_hash 必须与请求头 token
-- 的哈希一致（不能写一行自己之后都改不了、或预埋别人哈希的行）。
drop policy if exists together_rooms_insert on public.together_rooms;
create policy together_rooms_insert on public.together_rooms
    for insert to anon, authenticated
    with check (
        is_public
        and owner_token_hash = public.together_lobby_token_hash()
    );

-- update（心跳 upsert 的冲突分支走这里）：只有带对 owner token
-- 才能改这一行；改完仍须公开行且哈希与 token 一致。
drop policy if exists together_rooms_update on public.together_rooms;
create policy together_rooms_update on public.together_rooms
    for update to anon, authenticated
    using (owner_token_hash = public.together_lobby_token_hash())
    with check (
        is_public
        and owner_token_hash = public.together_lobby_token_hash()
    );

-- delete（房主退出/转私密）：同样只有 owner token 对得上才能删。
drop policy if exists together_rooms_delete on public.together_rooms;
create policy together_rooms_delete on public.together_rooms
    for delete to anon, authenticated
    using (owner_token_hash = public.together_lobby_token_hash());

-- 表级授权（RLS 之外 PostgREST 还需要 grant；具体行权限由上面策略收口）
grant select, insert, update, delete on public.together_rooms
    to anon, authenticated;
grant execute on function public.together_lobby_token_hash()
    to anon, authenticated;

-- ------------------------------------------------- 过期行物理清理（可选但推荐）
-- 列表靠 updated_at 过滤已经不会展示过期房间；物理删行只是防表膨胀。
-- 本函数 security definer 且不给 anon/authenticated 执行权，
-- 只能由 Dashboard 手动跑或 pg_cron 定时跑，客户端调不动。
create or replace function public.together_lobby_cleanup()
returns int language plpgsql security definer set search_path = public as $$
declare
    n int;
begin
    delete from public.together_rooms
     where updated_at < now() - interval '10 minutes';
    get diagnostics n = row_count;
    return n;
end $$;

revoke all on function public.together_lobby_cleanup() from public, anon, authenticated;

-- 启用 pg_cron 后可取消下面两行注释，每 10 分钟自动清理过期行：
-- create extension if not exists pg_cron;
-- select cron.schedule('together-lobby-cleanup', '*/10 * * * *',
--                      $$select public.together_lobby_cleanup()$$);

-- ------------------------------------------------- 防刷说明（现状与残余风险）
-- 已有防线：
--   1. 字段长度/人数/口令格式 check 约束，塞不进大文本与非法口令；
--   2. code 主键，同一口令最多一行；客户端心跳 20 秒一次、列表 limit 50；
--   3. updated_at 服务端强制 now()，刷行也只能让自己的行「新鲜」，
--      停刷 90 秒后自动从大厅消失，垃圾行靠 cleanup 物理删除；
--   4. owner token 防改/防删别人的行（见上）。
-- 残余风险（匿名写固有，RLS 层面无解，如实说明）：
--   任何人都能批量新造不同口令的假房间行刷满大厅（每行 90 秒过期，
--   需持续刷才能维持）。若真被刷，升级路径按成本排序：
--   a. Supabase Dashboard → API 设置里给 anon 角色加更严的速率限制；
--   b. 公开房改要求登录：insert/update/delete 策略 to 改 authenticated，
--      表加 owner_id uuid default auth.uid()，with check 再加
--      owner_id = auth.uid()，并按 owner 限同时在厅房间数（触发器计数）；
--   c. 客户端发布前过 Turnstile/hCaptcha，服务端 Edge Function 校验后写表。
-- 当前用户量下先用匿名 + 过期清理，够用且不挡未登录房主。
