<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { Lock, User } from '@element-plus/icons-vue'
import { useAuthStore } from '@/store/auth'
import AdminGrantHints from '@/views/users/AdminGrantHints.vue'

/**
 * 登录页。
 *
 * <h3>★ 登录成功去哪</h3>
 * <p>优先回 {@code redirect} 查询参数（守卫在跳登录页时带上的原路径），
 * 没有就回 {@code /knowledge}。</p>
 *
 * <h3>★ 记住 role</h3>
 * <p>登录响应里带 {@code role} —— 前端据此决定「显不显示知识库入口」。
 * <b>但真正的门在服务端</b>（{@code @RequireAdmin}），
 * 前端隐藏入口只是「别给普通用户看入口」。</p>
 */
const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

const formRef = ref<FormInstance>()
const form = reactive({ username: '', password: '' })
const loading = ref(false)

const rules: FormRules = {
  username: [{ required: true, message: '请输入用户名', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }],
}

/** 校验表单。 */
async function validateForm(): Promise<boolean> {
  if (!formRef.value) {
    return false
  }
  return formRef.value.validate().then(
    () => true,
    () => false,
  )
}

async function onSubmit(): Promise<void> {
  const valid = await validateForm()
  if (!valid) {
    return
  }
  loading.value = true
  try {
    await auth.login(form.username, form.password)
    ElMessage.success('登录成功')
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/knowledge'
    await router.replace(redirect)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '登录失败')
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <div class="login-card">
      <div class="login-head">
        <span class="brand-mark" aria-hidden="true"></span>
        <h1 class="login-title">agent-mvp · 管理台</h1>
        <p class="login-sub">智能体 / 知识 / 意图 / 数据通道 / 运营</p>
      </div>

      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        size="large"
        @submit.prevent="onSubmit"
      >
        <el-form-item label="用户名" prop="username">
          <el-input
            v-model="form.username"
            placeholder="请输入用户名"
            autocomplete="username"
            :prefix-icon="User"
            @keyup.enter="onSubmit"
          />
        </el-form-item>

        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            placeholder="请输入密码"
            autocomplete="current-password"
            show-password
            :prefix-icon="Lock"
            @keyup.enter="onSubmit"
          />
        </el-form-item>

        <el-button
          class="login-submit"
          type="primary"
          size="large"
          :loading="loading"
          @click="onSubmit"
        >
          登录
        </el-button>
      </el-form>

      <p class="login-hint">
        本管理台<b>只对管理员（ADMIN）开放</b>：非管理员账号会被挡在登录之外
        （服务端每个管理接口也都带管理员校验）。
      </p>

      <AdminGrantHints />
    </div>
  </div>
</template>

<style scoped>
.login-page {
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  background: var(--mvp-bg);
}

.login-card {
  width: 380px;
  max-width: 100%;
  padding: 28px 28px 20px;
  background: var(--mvp-surface);
  border: 1px solid var(--mvp-border);
  border-radius: 12px;
  box-shadow: 0 6px 24px rgb(0 0 0 / 6%);
}

.login-head {
  text-align: center;
  margin-bottom: 20px;
}

.brand-mark {
  display: inline-block;
  width: 10px;
  height: 10px;
  border-radius: 3px;
  background: var(--el-color-primary);
}

.login-title {
  margin: 10px 0 4px;
  font-size: 17px;
  font-weight: 600;
}

.login-sub {
  margin: 0;
  font-size: 12.5px;
  color: var(--mvp-text-faint);
}

.login-submit {
  width: 100%;
}

.login-hint {
  margin: 16px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--mvp-text-faint);
  text-align: center;
}
</style>
