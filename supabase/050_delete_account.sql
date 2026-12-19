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
