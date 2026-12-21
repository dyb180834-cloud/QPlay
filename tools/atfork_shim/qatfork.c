/*
 * libqatfork.so —— Android 5.x（API<23）车机的 __register_atfork no-op shim。
 *
 * ICCOA SDK 的 libovmsink.so / libusbio.so 都 import __register_atfork（bionic API 23 起才有），
 * Android 5.x 上 dlopen 必然失败、SDK init 被跳过。车机进程从不 fork，atfork 处理器
 * no-op 无副作用：本函数在加载 shim 后被 SDK 的未定义符号解析到，直接返回 0。
 *
 * 由 NDK clang 编译（tools/build_atfork_shim.sh），产物为标准编译器生成的完整 ELF，
 * 兼容各版本 bionic 的加载器校验。
 */
int __register_atfork(void (*prepare)(void), void (*parent)(void),
                      void (*child)(void)) {
    (void)prepare;
    (void)parent;
    (void)child;
    return 0;
}
