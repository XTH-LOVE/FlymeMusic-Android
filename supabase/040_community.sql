-- Flyme Music 0.4.0 方案 B：歌单社区（广场 / 点赞 / 评论 / 关注）
-- 在 Supabase Dashboard → SQL Editor 里整份执行一次即可（可重复执行，幂等）。
-- 表名带 community_ 前缀，避免与账号云同步（方案 A）等其它 playlists 类表撞名：
--   community_playlists / community_likes / community_comments / community_follows
-- 权限口径：公开读（未登录可浏览广场）；写必须登录且只能写自己的行（RLS）。
-- 客户端走 PostgREST：/rest/v1/community_* ，apikey=publishable key，
-- 登录后另带 Authorization: Bearer <用户 access_token>。

create extension if not exists pgcrypto;

-- ---------------------------------------------------------------- 歌单
create table if not exists public.community_playlists (
    id              uuid primary key default gen_random_uuid(),
    owner_id        uuid not null default auth.uid()
                    references auth.users (id) on delete cascade,
    -- 本地自建歌单 id：同一本地歌单重复发布走 upsert 更新，不产生重复帖
    source_local_id text not null,
    author_name     text not null check (char_length(btrim(author_name)) between 1 and 40),
    title           text not null check (char_length(btrim(title)) between 1 and 80),
    description     text not null default '' check (char_length(description) <= 500),
    category        text not null default '其他'
                    check (category in ('华语','欧美','日韩','纯音乐','治愈','运动','睡前','其他')),
    cover_url       text not null default '' check (char_length(cover_url) <= 2000),
    -- 曲目快照：客户端 Track.toJson 数组（已剔除 localUri 等本机字段）
    tracks          jsonb not null default '[]'::jsonb
                    check (jsonb_typeof(tracks) = 'array'
                           and jsonb_array_length(tracks) between 1 and 500),
    track_count     int not null check (track_count between 1 and 500),
    like_count      int not null default 0 check (like_count >= 0),
    comment_count   int not null default 0 check (comment_count >= 0),
    created_at      timestamptz not null default now(),
    updated_at      timestamptz not null default now(),
    unique (owner_id, source_local_id),
    check (track_count = jsonb_array_length(tracks))
);

create index if not exists community_playlists_hot_idx
    on public.community_playlists (like_count desc, created_at desc);
create index if not exists community_playlists_new_idx
    on public.community_playlists (created_at desc);
create index if not exists community_playlists_category_idx
    on public.community_playlists (category, like_count desc, created_at desc);
create index if not exists community_playlists_owner_idx
    on public.community_playlists (owner_id, created_at desc);

-- ---------------------------------------------------------------- 点赞
create table if not exists public.community_likes (
    playlist_id uuid not null references public.community_playlists (id) on delete cascade,
    user_id     uuid not null default auth.uid()
                references auth.users (id) on delete cascade,
    created_at  timestamptz not null default now(),
    primary key (playlist_id, user_id)
);
create index if not exists community_likes_user_idx
    on public.community_likes (user_id, created_at desc);

-- ---------------------------------------------------------------- 评论
create table if not exists public.community_comments (
    id          uuid primary key default gen_random_uuid(),
    playlist_id uuid not null references public.community_playlists (id) on delete cascade,
    author_id   uuid not null default auth.uid()
                references auth.users (id) on delete cascade,
    author_name text not null check (char_length(btrim(author_name)) between 1 and 40),
    body        text not null check (char_length(btrim(body)) between 1 and 500),
    created_at  timestamptz not null default now()
);
create index if not exists community_comments_playlist_idx
    on public.community_comments (playlist_id, created_at asc);

-- ---------------------------------------------------------------- 关注作者
create table if not exists public.community_follows (
    follower_id   uuid not null default auth.uid()
                  references auth.users (id) on delete cascade,
    followee_id   uuid not null references auth.users (id) on delete cascade,
    followee_name text not null default '' check (char_length(followee_name) <= 40),
    created_at    timestamptz not null default now(),
    primary key (follower_id, followee_id),
    check (follower_id <> followee_id)
);
create index if not exists community_follows_followee_idx
    on public.community_follows (followee_id);

-- ------------------------------------------------- 计数与 updated_at 触发器
create or replace function public.community_touch_playlist()
returns trigger language plpgsql as $$
begin
    new.updated_at := now();
    return new;
end $$;

drop trigger if exists community_playlists_touch on public.community_playlists;
create trigger community_playlists_touch
    before update on public.community_playlists
    for each row execute function public.community_touch_playlist();

-- 计数维护用 security definer：点赞/评论者不是歌单作者，
-- 若以调用者身份更新 playlists 会被 RLS 挡下。
create or replace function public.community_bump_like_count()
returns trigger language plpgsql security definer set search_path = public as $$
begin
    perform set_config('flyme.community_count_bump', '1', true);
    if tg_op = 'INSERT' then
        update public.community_playlists
           set like_count = like_count + 1 where id = new.playlist_id;
        perform set_config('flyme.community_count_bump', '0', true);
        return new;
    else
        update public.community_playlists
           set like_count = greatest(like_count - 1, 0) where id = old.playlist_id;
        perform set_config('flyme.community_count_bump', '0', true);
        return old;
    end if;
end $$;

drop trigger if exists community_likes_count on public.community_likes;
create trigger community_likes_count
    after insert or delete on public.community_likes
    for each row execute function public.community_bump_like_count();

create or replace function public.community_bump_comment_count()
returns trigger language plpgsql security definer set search_path = public as $$
begin
    perform set_config('flyme.community_count_bump', '1', true);
    if tg_op = 'INSERT' then
        update public.community_playlists
           set comment_count = comment_count + 1 where id = new.playlist_id;
        perform set_config('flyme.community_count_bump', '0', true);
        return new;
    else
        update public.community_playlists
           set comment_count = greatest(comment_count - 1, 0) where id = old.playlist_id;
        perform set_config('flyme.community_count_bump', '0', true);
        return old;
    end if;
end $$;

drop trigger if exists community_comments_count on public.community_comments;
create trigger community_comments_count
    after insert or delete on public.community_comments
    for each row execute function public.community_bump_comment_count();


-- ------------------------------------------------- 作者名派生与计数保护（防冒充）
-- author_name / followee_name 是展示名，绝不信任客户端传值：
-- 旧版 RLS 只校验 owner_id/author_id = auth.uid()，任何人直连
-- PostgREST 都能把 author_name 写成别人的名字冒充发布/评论。
-- 现在写入时由触发器按 profiles.nickname（其次账号元数据/邮箱
-- 前缀）派生覆盖，客户端传什么都无效；重跑本脚本还会把存量
-- 行的作者名一并纠正（见文件末尾回填）。
create or replace function public.community_display_name(p_user_id uuid)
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
-- 不给客户端直接 RPC 调用（否则能按 uid 探别人昵称/邮箱前缀）；
-- 只由下面的触发器在服务端调用
revoke all on function public.community_display_name(uuid)
    from public, anon, authenticated;

-- 歌单守卫（security definer：要调用已收回客户端执行权的
-- display_name）：作者名派生；普通用户不能改 owner/创建时间，
-- 也不能自报 like_count/comment_count。计数只由点赞/评论
-- 触发器维护，那条路径带事务级标记 flyme.community_count_bump
-- （PostgREST 客户端设不了这个 GUC），守卫据此放行计数变更；
-- 是否普通用户看 auth.role()（JWT 角色，definer 不改变它，
-- SQL 编辑器里为 null/service_role，不拦截管理员纠数）。
create or replace function public.community_guard_playlist()
returns trigger language plpgsql security definer
set search_path = public as $$
declare
    is_client boolean := coalesce(auth.role(), '') in ('anon', 'authenticated');
    is_bump boolean := coalesce(
        current_setting('flyme.community_count_bump', true), '') = '1';
begin
    new.author_name := public.community_display_name(new.owner_id);
    if tg_op = 'INSERT' then
        if is_client then
            new.like_count := 0;
            new.comment_count := 0;
            new.created_at := now();
        end if;
    else
        new.owner_id := old.owner_id;
        new.created_at := old.created_at;
        if is_client and not is_bump then
            new.like_count := old.like_count;
            new.comment_count := old.comment_count;
        end if;
    end if;
    return new;
end $$;

drop trigger if exists community_playlists_guard on public.community_playlists;
create trigger community_playlists_guard
    before insert or update on public.community_playlists
    for each row execute function public.community_guard_playlist();

create or replace function public.community_guard_comment()
returns trigger language plpgsql security definer
set search_path = public as $$
begin
    new.author_name := public.community_display_name(new.author_id);
    if tg_op = 'INSERT' and
       coalesce(auth.role(), '') in ('anon', 'authenticated') then
        new.created_at := now();
    end if;
    return new;
end $$;

drop trigger if exists community_comments_guard on public.community_comments;
create trigger community_comments_guard
    before insert or update on public.community_comments
    for each row execute function public.community_guard_comment();

create or replace function public.community_guard_follow()
returns trigger language plpgsql security definer
set search_path = public as $$
begin
    new.followee_name := public.community_display_name(new.followee_id);
    if tg_op = 'INSERT' and
       coalesce(auth.role(), '') in ('anon', 'authenticated') then
        new.created_at := now();
    end if;
    return new;
end $$;

drop trigger if exists community_follows_guard on public.community_follows;
create trigger community_follows_guard
    before insert or update on public.community_follows
    for each row execute function public.community_guard_follow();

-- 改昵称后存量帖子/评论/关注里的展示名跟随更新（profiles 表
-- 已存在时才挂；账号同步 SQL 后建的，重跑本脚本即可补挂）
create or replace function public.community_sync_author_name()
returns trigger language plpgsql security definer
set search_path = public as $$
declare
    v text := public.community_display_name(new.id);
begin
    update public.community_playlists set author_name = v
     where owner_id = new.id and author_name is distinct from v;
    update public.community_comments set author_name = v
     where author_id = new.id and author_name is distinct from v;
    update public.community_follows set followee_name = v
     where followee_id = new.id and followee_name is distinct from v;
    return new;
end $$;
revoke all on function public.community_sync_author_name()
    from public, anon, authenticated;

do $$
begin
    if to_regclass('public.profiles') is not null then
        execute 'drop trigger if exists community_profiles_name_sync '
              || 'on public.profiles';
        execute 'create trigger community_profiles_name_sync '
              || 'after insert or update of nickname on public.profiles '
              || 'for each row execute function '
              || 'public.community_sync_author_name()';
    end if;
end $$;

-- ---------------------------------------------------------------- RLS
alter table public.community_playlists enable row level security;
alter table public.community_likes     enable row level security;
alter table public.community_comments  enable row level security;
alter table public.community_follows   enable row level security;

-- 公开读：未登录（anon）也能逛广场、看点赞数与评论
drop policy if exists community_playlists_read on public.community_playlists;
create policy community_playlists_read on public.community_playlists
    for select to anon, authenticated using (true);

drop policy if exists community_likes_read on public.community_likes;
create policy community_likes_read on public.community_likes
    for select to anon, authenticated using (true);

drop policy if exists community_comments_read on public.community_comments;
create policy community_comments_read on public.community_comments
    for select to anon, authenticated using (true);

drop policy if exists community_follows_read on public.community_follows;
create policy community_follows_read on public.community_follows
    for select to anon, authenticated using (true);

-- 本人写：发布/改/删自己的歌单
drop policy if exists community_playlists_insert on public.community_playlists;
create policy community_playlists_insert on public.community_playlists
    for insert to authenticated with check (owner_id = auth.uid());

drop policy if exists community_playlists_update on public.community_playlists;
create policy community_playlists_update on public.community_playlists
    for update to authenticated
    using (owner_id = auth.uid()) with check (owner_id = auth.uid());

drop policy if exists community_playlists_delete on public.community_playlists;
create policy community_playlists_delete on public.community_playlists
    for delete to authenticated using (owner_id = auth.uid());

-- 点赞：只能以自己身份点/取消
drop policy if exists community_likes_insert on public.community_likes;
create policy community_likes_insert on public.community_likes
    for insert to authenticated with check (user_id = auth.uid());

drop policy if exists community_likes_delete on public.community_likes;
create policy community_likes_delete on public.community_likes
    for delete to authenticated using (user_id = auth.uid());

-- 评论：以自己身份发；删自己的，或歌单作者删自己帖下的评论（自助管理）
drop policy if exists community_comments_insert on public.community_comments;
create policy community_comments_insert on public.community_comments
    for insert to authenticated with check (author_id = auth.uid());

drop policy if exists community_comments_delete on public.community_comments;
create policy community_comments_delete on public.community_comments
    for delete to authenticated using (
        author_id = auth.uid()
        or exists (
            select 1 from public.community_playlists p
             where p.id = playlist_id and p.owner_id = auth.uid()
        )
    );

-- 关注：只能管理自己的关注关系
drop policy if exists community_follows_insert on public.community_follows;
create policy community_follows_insert on public.community_follows
    for insert to authenticated with check (follower_id = auth.uid());

drop policy if exists community_follows_update on public.community_follows;
create policy community_follows_update on public.community_follows
    for update to authenticated
    using (follower_id = auth.uid()) with check (follower_id = auth.uid());

drop policy if exists community_follows_delete on public.community_follows;
create policy community_follows_delete on public.community_follows
    for delete to authenticated using (follower_id = auth.uid());

-- 表级授权（RLS 之外 PostgREST 还需要 grant；写只给 authenticated）
grant select on public.community_playlists, public.community_likes,
                public.community_comments, public.community_follows
    to anon, authenticated;
grant insert, update, delete on public.community_playlists,
                public.community_follows to authenticated;
grant insert, delete on public.community_likes, public.community_comments
    to authenticated;

-- ------------------------------------------------- 存量纠正（幂等，可重复跑）
-- 把历史上客户端自报的作者名纠正为派生名，并按点赞/评论实表
-- 重算计数（防旧数据里冒充名/刷高的计数继续展示）
update public.community_playlists p
   set author_name = public.community_display_name(p.owner_id),
       like_count = (select count(*) from public.community_likes l
                      where l.playlist_id = p.id),
       comment_count = (select count(*) from public.community_comments cm
                         where cm.playlist_id = p.id)
 where p.author_name is distinct from
           public.community_display_name(p.owner_id)
    or p.like_count is distinct from
           (select count(*) from public.community_likes l
             where l.playlist_id = p.id)
    or p.comment_count is distinct from
           (select count(*) from public.community_comments cm
             where cm.playlist_id = p.id);
update public.community_comments
   set author_name = public.community_display_name(author_id)
 where author_name is distinct from
       public.community_display_name(author_id);
update public.community_follows
   set followee_name = public.community_display_name(followee_id)
 where followee_name is distinct from
       public.community_display_name(followee_id);
