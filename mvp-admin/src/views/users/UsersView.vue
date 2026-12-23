<script setup lang="ts">
/**
 * ★ 站 98：<b>账号与角色管理</b>。
 *
 * <h3>★ 它解决的是「怎么把人变成管理员」</h3>
 * <p>管理端（看板 / 变更审计 / 知识写侧）都要求 ADMIN 角色，
 * 而注册默认给 USER ⇒ 没有这一页，管理员只能去改数据库。</p>
 *
 * <p>★ 三条纪律（与后端一一对应）：</p>
 * <ol>
 *   <li><b>列表里没有密码哈希</b>（后端就不返回，前端也不留字段）；</li>
 *   <li><b>最后一个管理员不许降级 / 删除</b>（后端会拒绝，前端把原因显示出来）；</li>
 *   <li><b>每次提权都进变更审计</b>（「谁把谁提成了管理员」要能查到）。</li>
 * </ol>
 */
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  changePassword,
  createUser,
  deleteUser,
  fetchUsers,
  updateUser,
} from '@/api/users'
import type { AdminUserRow } from '@/types/api'
import { roleLabel } from './access'

/**
 * ★ 表格插槽里的 {@code row} 在类型上是 Element Plus 的 {@code DefaultRow}
 * ⇒ 模板里直接当 {@link AdminUserRow} 用会报类型错误。
 * <b>用这个函数收口</b>（而不是在模板里写 {@code as}）⇒ 只在一处做断言。
 */
function userRow(row: unknown): AdminUserRow {
  return row as AdminUserRow
}

const rows = ref<AdminUserRow[]>([])
const total = ref(0)
const limit = ref(20)
const offset = ref(0)
const keyword = ref('')
const loading = ref(false)
const failed = ref('')
const caliber = ref('')

/** 建号对话框。 */
const createVisible = ref(false)
const createForm = reactive({ username: '', password: '', nickname: '', role: 'USER' })

/** 改密对话框。 */
const pwdVisible = ref(false)
const pwdForm = reactive({ userId: '', username: '', oldPassword: '', newPassword: '' })

async function load(): Promise<void> {
  loading.value = true
  failed.value = ''
  try {
    const page = await fetchUsers(limit.value, offset.value, keyword.value)
    rows.value = page.rows ?? []
    total.value = page.total ?? 0
    caliber.value = page.口径 ?? ''
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function search(): void {
  offset.value = 0
  void load()
}

function onPage(page: number): void {
  offset.value = (page - 1) * limit.value
  void load()
}

async function onCreate(): Promise<void> {
  try {
    await createUser({ ...createForm })
    ElMessage.success('账号已创建')
    createVisible.value = false
    createForm.username = ''
    createForm.password = ''
    createForm.nickname = ''
    createForm.role = 'USER'
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

/** 提权 / 降权。 */
async function onToggleRole(row: AdminUserRow): Promise<void> {
  const next = row.role === 'ADMIN' ? 'USER' : 'ADMIN'
  const verb = next === 'ADMIN' ? '提升为管理员' : '降为普通用户'
  try {
    await ElMessageBox.confirm(`确定把「${row.username}」${verb}？`, '确认', {
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    await updateUser(row.userId, { role: next })
    ElMessage.success('角色已更新')
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

async function onRename(row: AdminUserRow): Promise<void> {
  try {
    const { value } = await ElMessageBox.prompt('新昵称', '改昵称', {
      inputValue: row.nickname ?? '',
    })
    await updateUser(row.userId, { nickname: value })
    ElMessage.success('昵称已更新')
    await load()
  } catch (e) {
    if (e instanceof Error && e.message) {
      ElMessage.error(e.message)
    }
  }
}

function openPassword(row: AdminUserRow): void {
  pwdForm.userId = row.userId
  pwdForm.username = row.username
  pwdForm.oldPassword = ''
  pwdForm.newPassword = ''
  pwdVisible.value = true
}

async function onChangePassword(): Promise<void> {
  try {
    await changePassword({ ...pwdForm })
    ElMessage.success('密码已修改（该账号的旧令牌已失效）')
    pwdVisible.value = false
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

async function onDelete(row: AdminUserRow): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `确定删除账号「${row.username}」？★ 不可恢复。`,
      '确认',
      { type: 'warning' },
    )
  } catch {
    return
  }
  try {
    await deleteUser(row.userId)
    ElMessage.success('账号已删除')
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

onMounted(load)
</script>

<template>
  <section class="users">
    <header class="users-head">
      <div>
        <h2 class="users-title">账号与角色</h2>
        <p class="users-sub">
          管理端只对 <b>ADMIN</b> 开放。★ 提权会写进<b>变更审计</b>，事后可查。
        </p>
      </div>
      <el-button type="primary" @click="createVisible = true">新建账号</el-button>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="users-alert" />
    <el-alert
      v-else-if="caliber"
      type="info"
      :closable="false"
      :title="`口径：${caliber}`"
      class="users-alert"
    />

    <div class="users-toolbar">
      <el-input
        v-model="keyword"
        placeholder="按登录名 / 昵称 / userId 过滤"
        clearable
        class="users-search"
        @keyup.enter="search"
        @clear="search"
      />
      <el-button @click="search">查询</el-button>
    </div>

    <el-table :data="rows" v-loading="loading" size="small" empty-text="没有匹配的账号">
      <el-table-column prop="username" label="登录名" min-width="130" />
      <el-table-column prop="nickname" label="昵称" min-width="110" />
      <el-table-column label="角色" width="100">
        <template #default="{ row }">
          <el-tag :type="userRow(row).role === 'ADMIN' ? 'danger' : 'info'" size="small">
            {{ roleLabel(userRow(row).role) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="status" label="状态" width="90" />
      <el-table-column label="操作" width="260">
        <template #default="{ row }">
          <el-button size="small" @click="onToggleRole(userRow(row))">
            {{ userRow(row).role === 'ADMIN' ? '降权' : '提权' }}
          </el-button>
          <el-button size="small" @click="onRename(userRow(row))">改昵称</el-button>
          <el-button size="small" @click="openPassword(userRow(row))">改密</el-button>
          <el-button size="small" type="danger" @click="onDelete(userRow(row))">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-pagination
      class="users-page"
      layout="total, prev, pager, next"
      :total="total"
      :page-size="limit"
      :current-page="offset / limit + 1"
      @current-change="onPage"
    />

    <!-- ── 建号 ──────────────────────────────────────────────────── -->
    <el-dialog v-model="createVisible" title="新建账号" width="420px">
      <el-form label-width="80px">
        <el-form-item label="登录名">
          <el-input v-model="createForm.username" placeholder="3–32 个字符" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input v-model="createForm.password" type="password" placeholder="至少 6 位" />
        </el-form-item>
        <el-form-item label="昵称">
          <el-input v-model="createForm.nickname" placeholder="可空" />
        </el-form-item>
        <el-form-item label="角色">
          <el-select v-model="createForm.role" style="width: 100%">
            <el-option label="普通用户（USER）" value="USER" />
            <el-option label="管理员（ADMIN）" value="ADMIN" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" @click="onCreate">创建</el-button>
      </template>
    </el-dialog>

    <!-- ── 改密 ──────────────────────────────────────────────────── -->
    <el-dialog v-model="pwdVisible" title="修改密码" width="420px">
      <el-form label-width="90px">
        <el-form-item label="账号">
          <span>{{ pwdForm.username }}</span>
        </el-form-item>
        <el-form-item label="原密码">
          <el-input v-model="pwdForm.oldPassword" type="password" />
        </el-form-item>
        <el-form-item label="新密码">
          <el-input v-model="pwdForm.newPassword" type="password" placeholder="至少 6 位" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="pwdVisible = false">取消</el-button>
        <el-button type="primary" @click="onChangePassword">确认修改</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.users {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.users-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.users-title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
}

.users-sub {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--mvp-text-dim);
}

.users-alert {
  margin: 0;
}

.users-toolbar {
  display: flex;
  gap: 8px;
  align-items: center;
}

.users-search {
  max-width: 320px;
}

.users-page {
  justify-content: flex-end;
}
</style>
