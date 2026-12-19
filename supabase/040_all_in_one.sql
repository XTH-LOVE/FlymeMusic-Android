-- Flyme Music 0.4.0 Supabase 建表总脚本（幂等，可重复跑，不删数据）
-- 用法：Supabase 控制台 SQL Editor 全选粘贴运行一次即可。
-- 含四部分：1账号云同步(profiles/user_data) 2歌单社区(community_*)
--           3一起听大厅(together_rooms) 4头像存储桶(avatars)
-- 另需手动：Authentication 启用 Email；Magic Link 与 Confirm signup 邮件模板正文加 {{ .Token }} 验证码占位符。

-- ===== 第一部分：账号云同步 =====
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

-- ===== 第二部分：歌单社区 =====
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

-- ===== 第三部分：一起听大厅 =====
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

-- ===== 第四部分：头像存储桶 =====
-- 头像存储桶（可选，手动在 Supabase 控制台 SQL 编辑器运行一次；
-- 本文件幂等，可重复运行，不会删除已有头像对象）
-- 不运行也不影响 App：本地选图头像会存本机并如实提示不能跨设备同步。
-- 运行后：App 选图头像自动上传到 avatars 桶（{userId}/avatar.jpg），
-- 公开链接写进 profiles.avatar_url，换设备登录即可看到同一头像；
-- App「移除头像」会 DELETE 这个对象（靠下面的 owner delete 策略），
-- 只清链接不删文件的话旧链接永远能打开，所以 delete 策略必须有。
-- 前置：profiles 表来自 supabase/040_account_sync.sql（或直接跑
-- supabase/040_all_in_one.sql，里面已含本文件全部内容）。
-- 安全口径：图片公开可读（头像本就是公开资料）；只有登录用户能
-- 上传/覆盖/删除自己那一个固定路径 {uid}/avatar.jpg，不能动
-- 别人的头像，也不能往桶里塞任意文件（路径写死、只收 JPEG、
-- 单文件上限 2MB，App 实际上传的是 512px JPEG，远小于上限）。

insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('avatars', 'avatars', true, 2097152, array['image/jpeg'])
on conflict (id) do update
  set public = true,
      file_size_limit = 2097152,
      allowed_mime_types = array['image/jpeg'];

-- 公开读：未登录也能看头像（公开链接免登录打开，App 上传后会
-- 亲自验证这一点，验证不过不采用链接）
drop policy if exists "avatars public read" on storage.objects;
create policy "avatars public read"
  on storage.objects for select
  to anon, authenticated
  using (bucket_id = 'avatars');

-- 写：只许本人固定路径 {uid}/avatar.jpg（旧版只校验第一层
-- 文件夹，本人文件夹下任意文件名都能塞，现收紧为唯一路径）
drop policy if exists "avatars owner insert" on storage.objects;
create policy "avatars owner insert"
  on storage.objects for insert
  to authenticated
  with check (
    bucket_id = 'avatars'
    and name = auth.uid()::text || '/avatar.jpg'
  );

drop policy if exists "avatars owner update" on storage.objects;
create policy "avatars owner update"
  on storage.objects for update
  to authenticated
  using (
    bucket_id = 'avatars'
    and name = auth.uid()::text || '/avatar.jpg'
  )
  with check (
    bucket_id = 'avatars'
    and name = auth.uid()::text || '/avatar.jpg'
  );

drop policy if exists "avatars owner delete" on storage.objects;
create policy "avatars owner delete"
  on storage.objects for delete
  to authenticated
  using (
    bucket_id = 'avatars'
    and name = auth.uid()::text || '/avatar.jpg'
  );

-- 运行后自检（结果应为一行：avatars / true / 2097152）：
select id, public, file_size_limit
  from storage.buckets
 where id = 'avatars';

-- ===== 050_delete_account.sql =====
-- Flyme Music 账号删除（App 内「删除账号」入口的服务端闭环）
--
-- 背景：删除 auth.users 需要管理员权限，service_role key 绝不能
-- 放进 App。因此提供一个 security definer RPC：无参数、只删
-- auth.uid() 本人，登录用户只能删自己，删不了别人。
--
-- 执行方式：在 Supabase 控制台 SQL 编辑器整份运行一次。
-- 未执行前，App 内删除会走降级路径（删本人云端数据行 + 退出
-- 登录），并如实提示登录账号本身还没删掉。
--
-- 删除范围：auth.users 本行，profiles / user_data /
-- community_playlists / community_likes / community_comments /
-- community_follows 均已建 on delete cascade 外键，随之删除。
-- 头像 Storage 对象由客户端在调用 RPC 前先删（storage.objects
-- 存在时 auth 用户删除会被外键挡住）；这里再兜底删一次。

create or replace function public.delete_own_account()
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
    uid uuid := auth.uid();
begin
    if uid is null then
        raise exception 'not authenticated';
    end if;
    -- 头像对象兜底（桶不存在时跳过，不挡删号）
    begin
        delete from storage.objects
        where bucket_id = 'avatars'
          and name = uid::text || '/avatar.jpg';
    exception when undefined_table then
        null;
    end;
    delete from auth.users where id = uid;
end;
$$;

revoke all on function public.delete_own_account() from public;
revoke all on function public.delete_own_account() from anon;
grant execute on function public.delete_own_account() to authenticated;
