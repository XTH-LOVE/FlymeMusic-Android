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
