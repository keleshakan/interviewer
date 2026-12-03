const { createRouter, createWebHistory } = VueRouter;

const router = createRouter({
    history: createWebHistory(),
    routes: [
        {
            path: '/',
            redirect: () => {
                // Check if user is authenticated, redirect to dashboard or login
                return '/dashboard';
            }
        },
        {
            path: '/login',
            name: 'Login',
            component: () => Promise.resolve(LoginComponent),
            meta: { requiresAuth: false }
        },
        {
            path: '/register',
            name: 'Register',
            component: () => Promise.resolve(RegisterComponent),
            meta: { requiresAuth: false }
        },
        {
            path: '/dashboard',
            name: 'Dashboard',
            component: () => Promise.resolve(DashboardComponent),
            meta: { requiresAuth: true }
        }
    ]
});

router.beforeEach((to, from, next) => {
    const isAuthenticated = localStorage.getItem('authenticated') === 'true';

    if (to.meta.requiresAuth && !isAuthenticated) {
        next('/login');
    } else if ((to.path === '/login' || to.path === '/register') && isAuthenticated) {
        next('/dashboard');
    } else {
        next();
    }
});

export default router;
