-- Flyme Music 创意工坊（主题投稿 / LX 音源分享码）
-- 在 Supabase Dashboard → SQL Editor 里整份执行一次即可（可重复执行，幂等）。
-- 表名带 workshop_ 前缀：
--   workshop_items    投稿（kind=theme 主题包 manifest / kind=lx_source LX 脚本）
--   workshop_installs 安装记录（登录用户安装才计数，防刷安装量）
-- 权限口径：公开读已发布投稿（未登录可浏览/预览/安装到本机）；
-- 写必须登录且只能写自己的行（RLS）。精选（is_featured）与下架
-- （status=hidden）只有管理员在 SQL Editor 里改，客户端改不了
-- （守卫触发器拦截，见下）。
-- 客户端走 PostgREST：/rest/v1/workshop_* ，apikey=<publishable key>，
-- 登录后另带 Authorization: Bearer <用户 access_token>。
--
-- 精选上架示例（管理员在 SQL Editor 执行，share_code 换成目标投稿的分享码）：
--   update public.workshop_items set is_featured = true
--    where share_code = 'ABCD2345';
-- 下架示例：
--   update public.workshop_items set status = 'hidden'
--    where share_code = 'ABCD2345';
--
-- 注意：LX 脚本投稿是用户自愿公开分享的脚本正文，App 不内置任何
-- 第三方脚本；安装前客户端会展示来源/域名/指纹并要求确认。
-- 投稿者须确保自己有权分享（自写或已获授权），侵权投稿请用上面
-- 的下架语句处理。

create extension if not exists pgcrypto;

-- ---------------------------------------------------------------- 投稿
create table if not exists public.workshop_items (
    id              uuid primary key default gen_random_uuid(),
    owner_id        uuid not null default auth.uid()
                    references auth.users (id) on delete cascade,
    kind            text not null check (kind in ('theme', 'lx_source')),
    -- 本地来源 id：主题=manifest id（user-*），音源=脚本 sha256；
    -- 同一本地作品重复投稿走 upsert 更新，不产生重复帖、分享码不变
    source_local_id text not null check (char_length(source_local_id) between 1 and 128),
    author_name     text not null check (char_length(btrim(author_name)) between 1 and 40),
    title           text not null check (char_length(btrim(title)) between 1 and 80),
    description     text not null default '' check (char_length(description) <= 500),
    -- theme: 主题包 manifest JSON（schema 1，客户端严格校验后才安装；
    --        只带 manifest，不带 zip 资产图，preview/空状态图片引用
    --        投稿时由客户端剥离）
    -- lx_source: {"script": "<LX 脚本正文>", "version": "...", ...}
    payload         jsonb not null check (jsonb_typeof(payload) = 'object'),
    payload_sha256  text not null default '' check (char_length(payload_sha256) <= 64),
    -- 分享码：服务端生成（8 位无歧义字符），别人凭码直达预览/安装
    share_code      text not null unique
                    check (share_code ~ '^[A-HJ-NP-Z2-9]{8}$'),
    is_featured     boolean not null default false,
    status          text not null default 'published'
                    check (status in ('published', 'hidden')),
    install_count   int not null default 0 check (install_count >= 0),
    created_at      timestamptz not null default now(),
    updated_at      timestamptz not null default now(),
    unique (owner_id, kind, source_local_id),
    -- 载荷大小封顶（与客户端上限对齐：主题 manifest 256KB、
    -- LX 脚本 2MB；jsonb 存储体积留一点余量）
    check (
        (kind = 'theme' and pg_column_size(payload) <= 307200)
        or (kind = 'lx_source' and pg_column_size(payload) <= 2306867)
    ),
    check (kind <> 'theme' or (payload ->> 'id') like 'user-%'),
    check (kind <> 'lx_source'
           or char_length(coalesce(payload ->> 'script', '')) between 1 and 2097152)
);

create index if not exists workshop_items_featured_idx
    on public.workshop_items (is_featured desc, install_count desc, created_at desc)
    where status = 'published';
create index if not exists workshop_items_kind_hot_idx
    on public.workshop_items (kind, install_count desc, created_at desc)
    where status = 'published';
create index if not exists workshop_items_kind_new_idx
    on public.workshop_items (kind, created_at desc)
    where status = 'published';
create index if not exists workshop_items_owner_idx
    on public.workshop_items (owner_id, created_at desc);

-- ---------------------------------------------------------------- 安装记录
create table if not exists public.workshop_installs (
    item_id    uuid not null references public.workshop_items (id) on delete cascade,
    user_id    uuid not null default auth.uid()
               references auth.users (id) on delete cascade,
    created_at timestamptz not null default now(),
    primary key (item_id, user_id)
);
create index if not exists workshop_installs_user_idx
    on public.workshop_installs (user_id, created_at desc);

-- ------------------------------------------------- 作者名派生（防冒充）
-- 与 community_display_name 同口径但自带一份：工坊 SQL 可独立执行，
-- 不依赖 040_community.sql 是否跑过。author_name 不信任客户端传值，
-- 写入时按 profiles.nickname（其次账号元数据/邮箱前缀）派生覆盖。
create or replace function public.workshop_display_name(p_user_id uuid)
returns text language plpgsql stable security definer
set search_path = public as $$
declare
    v text;
begin
    begin
        select nullif(btrim(nickname), '') into v
          from public.profiles where id = p_user_id;
    exception when undefined_table then
        v := null; -- 账号同步表还没建时走元数据兜底
    end;
    if v is null then
        select coalesce(
                   nullif(btrim(raw_user_meta_data ->> 'nickname'), ''),
                   nullif(btrim(raw_user_meta_data ->> 'display_name'), ''),
                   nullif(btrim(raw_user_meta_data ->> 'name'), ''),
                   nullif(btrim(raw_user_meta_data ->> 'username'), ''),
                   nullif(split_part(email, '@', 1), '')
               )
          into v
          from auth.users where id = p_user_id;
    end if;
    return left(coalesce(v, '一位听友'), 40);
end $$;
revoke all on function public.workshop_display_name(uuid)
    from public, anon, authenticated;

-- 分享码生成：8 位无歧义字母数字（去掉 I/O/0/1），撞码重试。
create or replace function public.workshop_new_share_code()
returns text language plpgsql volatile security definer
set search_path = public as $$
declare
    alphabet constant text := 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
    code text;
    i int;
    tries int := 0;
begin
    loop
        code := '';
        for i in 1..8 loop
            code := code || substr(
                alphabet,
                1 + floor(random() * length(alphabet))::int,
                1);
        end loop;
        exit when not exists (
            select 1 from public.workshop_items where share_code = code);
        tries := tries + 1;
        if tries > 20 then
            raise exception 'share code generation failed';
        end if;
    end loop;
    return code;
end $$;
revoke all on function public.workshop_new_share_code()
    from public, anon, authenticated;

-- 投稿守卫：作者名派生；普通客户端不能自封精选、不能改分享码/
-- 状态/安装量/作者/创建时间。计数只由安装触发器维护（事务级标记
-- flyme.workshop_count_bump，PostgREST 客户端设不了这个 GUC）。
-- 是否普通客户端看 auth.role()（SQL 编辑器里为 null/service_role，
-- 不拦截管理员上精选/下架/纠数）。
create or replace function public.workshop_guard_item()
returns trigger language plpgsql security definer
set search_path = public as $$
declare
    is_client boolean := coalesce(auth.role(), '') in ('anon', 'authenticated');
    is_bump boolean := coalesce(
        current_setting('flyme.workshop_count_bump', true), '') = '1';
begin
    new.author_name := public.workshop_display_name(new.owner_id);
    new.updated_at := now();
    if tg_op = 'INSERT' then
        if is_client then
            new.is_featured := false;
            new.status := 'published';
            new.install_count := 0;
            new.created_at := now();
            -- 分享码一律服务端生成，客户端传什么都覆盖
            new.share_code := public.workshop_new_share_code();
        elsif new.share_code is null or btrim(new.share_code) = '' then
            new.share_code := public.workshop_new_share_code();
        end if;
    else
        new.owner_id := old.owner_id;
        new.kind := old.kind;
        new.source_local_id := old.source_local_id;
        new.share_code := old.share_code;
        new.created_at := old.created_at;
        if is_client and not is_bump then
            new.is_featured := old.is_featured;
            new.status := old.status;
            new.install_count := old.install_count;
        end if;
    end if;
    return new;
end $$;
revoke all on function public.workshop_guard_item()
    from public, anon, authenticated;
drop trigger if exists workshop_items_guard on public.workshop_items;
create trigger workshop_items_guard
    before insert or update on public.workshop_items
    for each row execute function public.workshop_guard_item();

-- 安装计数维护用 security definer：安装者不是投稿作者，
-- 若以调用者身份更新 items 会被 RLS 挡下。
create or replace function public.workshop_bump_install_count()
returns trigger language plpgsql security definer set search_path = public as $$
begin
    perform set_config('flyme.workshop_count_bump', '1', true);
    if tg_op = 'INSERT' then
        update public.workshop_items
           set install_count = install_count + 1 where id = new.item_id;
        perform set_config('flyme.workshop_count_bump', '0', true);
        return new;
    else
        update public.workshop_items
           set install_count = greatest(install_count - 1, 0)
         where id = old.item_id;
        perform set_config('flyme.workshop_count_bump', '0', true);
        return old;
    end if;
end $$;
revoke all on function public.workshop_bump_install_count()
    from public, anon, authenticated;
drop trigger if exists workshop_installs_count on public.workshop_installs;
create trigger workshop_installs_count
    after insert or delete on public.workshop_installs
    for each row execute function public.workshop_bump_install_count();

-- 改昵称后存量投稿的展示名跟随更新（profiles 表已存在时才挂）
create or replace function public.workshop_sync_author_name()
returns trigger language plpgsql security definer
set search_path = public as $$
declare
    v text := public.workshop_display_name(new.id);
begin
    update public.workshop_items set author_name = v
     where owner_id = new.id and author_name is distinct from v;
    return new;
end $$;
revoke all on function public.workshop_sync_author_name()
    from public, anon, authenticated;
do $$
begin
    if to_regclass('public.profiles') is not null then
        execute 'drop trigger if exists workshop_profiles_name_sync '
              || 'on public.profiles';
        execute 'create trigger workshop_profiles_name_sync '
              || 'after insert or update of nickname on public.profiles '
              || 'for each row execute function '
              || 'public.workshop_sync_author_name()';
    end if;
end $$;

-- ---------------------------------------------------------------- RLS
alter table public.workshop_items    enable row level security;
alter table public.workshop_installs enable row level security;

-- 公开读已发布投稿；作者本人能看到自己被下架的投稿
drop policy if exists workshop_items_read on public.workshop_items;
create policy workshop_items_read on public.workshop_items
    for select to anon, authenticated
    using (status = 'published' or owner_id = auth.uid());
-- 安装记录只读自己的（客户端查「我装过哪些」）
drop policy if exists workshop_installs_read on public.workshop_installs;
create policy workshop_installs_read on public.workshop_installs
    for select to authenticated using (user_id = auth.uid());

-- 本人写：投稿/改/删自己的
drop policy if exists workshop_items_insert on public.workshop_items;
create policy workshop_items_insert on public.workshop_items
    for insert to authenticated with check (owner_id = auth.uid());
drop policy if exists workshop_items_update on public.workshop_items;
create policy workshop_items_update on public.workshop_items
    for update to authenticated
    using (owner_id = auth.uid()) with check (owner_id = auth.uid());
drop policy if exists workshop_items_delete on public.workshop_items;
create policy workshop_items_delete on public.workshop_items
    for delete to authenticated using (owner_id = auth.uid());

-- 安装记录：只能以自己身份记/撤
drop policy if exists workshop_installs_insert on public.workshop_installs;
create policy workshop_installs_insert on public.workshop_installs
    for insert to authenticated with check (user_id = auth.uid());
drop policy if exists workshop_installs_delete on public.workshop_installs;
create policy workshop_installs_delete on public.workshop_installs
    for delete to authenticated using (user_id = auth.uid());

-- 表级授权（RLS 之外 PostgREST 还需要 grant；写只给 authenticated）
grant select on public.workshop_items to anon, authenticated;
grant insert, update, delete on public.workshop_items to authenticated;
grant select, insert, delete on public.workshop_installs to authenticated;

-- ------------------------------------------------- 存量纠正（幂等，可重复跑）
update public.workshop_items w
   set author_name = public.workshop_display_name(w.owner_id),
       install_count = (select count(*) from public.workshop_installs i
                         where i.item_id = w.id)
 where w.author_name is distinct from
           public.workshop_display_name(w.owner_id)
    or w.install_count is distinct from
           (select count(*) from public.workshop_installs i
             where i.item_id = w.id);
