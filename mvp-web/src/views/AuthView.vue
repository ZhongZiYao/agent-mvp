<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { useAuthStore } from '@/store/auth'

/**
 * 登录 / 注册页。
 *
 * <h3>★ 设计取舍</h3>
 * <ul>
 *   <li><b>登录与注册同一页切换</b>，不做两个路由 ——
 *       对 demo 来说，少一个路由就少一处要维护的跳转逻辑；</li>
 *   <li><b>表单校验交给 Element Plus</b>（{@code el-form} 的 rules）——
 *       它自带错误提示与聚焦，手写要写很多；</li>
 *   <li><b>错误提示用 {@code ElMessage}</b>，而不是自己画 toast。</li>
 * </ul>
 *
 * <p><b>⚠️ 密码框不做「显示密码」</b>：那是浏览器原生能力
 * （{@code type="password"} + 浏览器自己的眼睛图标），够了。</p>
 */
const auth = useAuthStore()

/** 当前是登录还是注册。 */
const mode = ref<'login' | 'register'>('login')

const formRef = ref<FormInstance>()
const loading = ref(false)

const form = reactive({
  username: '',
  password: '',
  nickname: '',
})

/** 校验规则 —— 与后端 {@code UserAccountService} 的约束保持一致。 */
const rules = computed<FormRules>(() => ({
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { min: 3, max: 32, message: '用户名长度须为 3–32 个字符', trigger: 'blur' },
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 6, max: 64, message: '密码长度须为 6–64 位', trigger: 'blur' },
  ],
}))

async function submit(): Promise<void> {
  if (!formRef.value) {
    return
  }
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) {
    return
  }

  loading.value = true
  try {
    if (mode.value === 'login') {
      await auth.login(form.username, form.password)
      ElMessage.success('登录成功')
    } else {
      await auth.register(form.username, form.password, form.nickname || undefined)
      ElMessage.success('注册成功，已自动登录')
    }
  } catch (e) {
    // 业务错误（用户名占用 / 密码错）由后端给出明确 message
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  } finally {
    loading.value = false
  }
}

function switchMode(next: 'login' | 'register'): void {
  mode.value = next
  formRef.value?.clearValidate()
}
</script>

<template>
  <div class="auth-page">
    <div class="auth-card">
      <div class="auth-head">
        <div class="auth-mark" aria-hidden="true">
          <span></span><span></span><span></span><span></span>
        </div>
        <h1 class="auth-title">智能客服</h1>
        <p class="auth-sub">
          {{ mode === 'login' ? '登录后开始对话' : '创建账户后自动登录' }}
        </p>
      </div>

      <!-- 模式切换 -->
      <div class="mode-tabs" role="tablist">
        <button
          type="button"
          role="tab"
          class="mode-tab"
          :class="{ active: mode === 'login' }"
          :aria-selected="mode === 'login'"
          @click="switchMode('login')"
        >
          登录
        </button>
        <button
          type="button"
          role="tab"
          class="mode-tab"
          :class="{ active: mode === 'register' }"
          :aria-selected="mode === 'register'"
          @click="switchMode('register')"
        >
          注册
        </button>
      </div>

      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        size="large"
        @submit.prevent="submit"
      >
        <el-form-item label="用户名" prop="username">
          <el-input
            v-model="form.username"
            placeholder="3–32 个字符"
            autocomplete="username"
            clearable
          />
        </el-form-item>

        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            placeholder="至少 6 位"
            :autocomplete="mode === 'login' ? 'current-password' : 'new-password'"
            @keyup.enter="submit"
          />
        </el-form-item>

        <el-form-item v-if="mode === 'register'" label="昵称（可选）" prop="nickname">
          <el-input v-model="form.nickname" placeholder="展示用，可留空" clearable />
        </el-form-item>

        <el-button
          class="submit-btn"
          type="primary"
          size="large"
          :loading="loading"
          native-type="submit"
        >
          {{ mode === 'login' ? '登录' : '注册并登录' }}
        </el-button>
      </el-form>

      <p class="auth-foot">
        {{ mode === 'login' ? '还没有账户？' : '已有账户？' }}
        <button
          type="button"
          class="link-btn"
          @click="switchMode(mode === 'login' ? 'register' : 'login')"
        >
          {{ mode === 'login' ? '去注册' : '去登录' }}
        </button>
      </p>
    </div>
  </div>
</template>

<style scoped>
.auth-page {
  min-height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 32px 16px;
  background: var(--c-bg);
}

.auth-card {
  width: 100%;
  max-width: 400px;
  padding: 32px 28px 24px;
  background: var(--c-surface);
  border: 1px solid var(--c-border);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-md);
}

.auth-head {
  text-align: center;
  margin-bottom: 24px;
}

/* 四点阵列标识 —— 与侧栏头像同一套语言 */
.auth-mark {
  width: 44px;
  height: 44px;
  margin: 0 auto 14px;
  border-radius: 12px;
  display: grid;
  grid-template-columns: repeat(2, 7px);
  grid-template-rows: repeat(2, 7px);
  place-content: center;
  gap: 4px;
  background: var(--c-accent);
}

.auth-mark span {
  width: 7px;
  height: 7px;
  border-radius: 2px;
  background: var(--c-on-accent);
  opacity: 0.9;
}

.auth-title {
  margin: 0 0 6px;
  font-size: 20px;
  font-weight: 600;
  letter-spacing: -0.01em;
}

.auth-sub {
  margin: 0;
  font-size: 13px;
  color: var(--c-text-dim);
}

/* 模式切换 */
.mode-tabs {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 4px;
  padding: 4px;
  margin-bottom: 20px;
  background: var(--c-surface-3);
  border-radius: var(--radius);
}

.mode-tab {
  height: 32px;
  border-radius: var(--radius-sm);
  font-size: 13px;
  font-weight: 500;
  color: var(--c-text-dim);
  transition:
    background var(--t-fast) var(--ease),
    color var(--t-fast) var(--ease);
}

.mode-tab.active {
  background: var(--c-surface);
  color: var(--c-text);
  box-shadow: var(--shadow-sm);
}

.submit-btn {
  width: 100%;
  margin-top: 4px;
  /* Element Plus 的 primary 与我们的 --c-accent 对齐（见 style.css 的主题覆盖） */
  font-weight: 500;
}

.auth-foot {
  margin: 18px 0 0;
  text-align: center;
  font-size: 13px;
  color: var(--c-text-dim);
}

.link-btn {
  color: var(--c-accent);
  font-size: 13px;
  font-weight: 500;
}

.link-btn:hover {
  text-decoration: underline;
}
</style>
