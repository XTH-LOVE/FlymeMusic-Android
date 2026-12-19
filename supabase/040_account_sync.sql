-- Flyme Music 0.4.0 账号云同步建表脚本
--
-- 用法：在 Supabase 控制台打开本项目 -> SQL Editor -> New query，
-- 把本文件全部内容粘贴进去，点 Run。脚本可重复运行（幂等），
-- 不会删除已有数据。
--
-- 另外还要在控制台确认两处 Auth 设置（不在 SQL 范围内）：
-- 1. Authentication -> Providers -> Email：保持启用。
-- 2. Authentication -> Email Templates -> Magic Link 与
--    Confirm signup 两个模板的正文里都要包含验证码占位符
--    {{ .Token }}（例如加一行：你的验证码是 {{ .Token }}）。
--    默认模板只有登录链接、没有数字验证码，App 里填码登录会无码可填。
--
-- 安全模型：App 内嵌的是 publishable 公开密钥，本身不保密；
-- 真正的隔离靠下面的行级安全（RLS）：登录用户只能读写自己那几行，
-- 未登录（anon）没有任何策略，一律拒绝。切勿把 service_role
-- 私密密钥填进 App 或提交到仓库。

-- 个人资料：昵称 + 头像链接，一人一行
create table if not exists public.profiles (
    id uuid primary key references auth.users (id) on delete cascade,
    nickname text not null default ''
        check (char_length(nickname) <= 24),
    avatar_url text not null default ''
        check (char_length(avatar_url) <= 500),
    updated_at timestamptz not null default now()
);

-- 同步数据：按 kind 分段存 JSON，一人最多五行
-- kind: favorites（收藏）/ playlists（歌单）/ stats（统计）
--       settings（普通设置）/ theme（主题）
create table if not exists public.user_data (
    user_id uuid not null references auth.users (id) on delete cascade,
    kind text not null
        check (kind in ('favorites', 'playlists', 'stats', 'settings', 'theme')),
    payload jsonb not null default '{}'::jsonb,
    updated_at timestamptz not null default now(),
    primary key (user_id, kind)
);

alter table public.profiles enable row level security;
alter table public.user_data enable row level security;

-- 表级权限只给登录用户；行级再用 RLS 限定为本人
revoke all on public.profiles from anon;
revoke all on public.user_data from anon;
grant select, insert, update, delete on public.profiles to authenticated;
grant select, insert, update, delete on public.user_data to authenticated;

-- profiles：仅本人可读/建/改/删
drop policy if exists "profiles_select_own" on public.profiles;
create policy "profiles_select_own"
    on public.profiles for select
    to authenticated
    using (auth.uid() = id);

drop policy if exists "profiles_insert_own" on public.profiles;
create policy "profiles_insert_own"
    on public.profiles for insert
    to authenticated
    with check (auth.uid() = id);

drop policy if exists "profiles_update_own" on public.profiles;
create policy "profiles_update_own"
    on public.profiles for update
    to authenticated
    using (auth.uid() = id)
    with check (auth.uid() = id);

drop policy if exists "profiles_delete_own" on public.profiles;
create policy "profiles_delete_own"
    on public.profiles for delete
    to authenticated
    using (auth.uid() = id);

-- user_data：仅本人可读/建/改/删
drop policy if exists "user_data_select_own" on public.user_data;
create policy "user_data_select_own"
    on public.user_data for select
    to authenticated
    using (auth.uid() = user_id);

drop policy if exists "user_data_insert_own" on public.user_data;
create policy "user_data_insert_own"
    on public.user_data for insert
    to authenticated
    with check (auth.uid() = user_id);

drop policy if exists "user_data_update_own" on public.user_data;
create policy "user_data_update_own"
    on public.user_data for update
    to authenticated
    using (auth.uid() = user_id)
    with check (auth.uid() = user_id);

drop policy if exists "user_data_delete_own" on public.user_data;
create policy "user_data_delete_own"
    on public.user_data for delete
    to authenticated
    using (auth.uid() = user_id);
