package love.nairain.xiaoai.inline

import android.inputmethodservice.InputMethodService
import android.widget.FrameLayout
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.FieldUsingType

internal object ImeDexResolver {
    fun resolve(classLoader: ClassLoader, report: (String) -> Unit): ImeTargets {
        System.loadLibrary("dexkit")
        // 按宿主实际 ClassLoader 加载 DEX，涵盖其中的多个 DEX 和 split APK；用完立即释放。
        return DexKitBridge.create(classLoader, false).use { bridge ->
            val inputViews = bridge.findMethod {
                matcher {
                    name = "onCreateInputView"
                    returnType = "android.view.View"
                    paramTypes()
                }
            }.filter {
                val type = Class.forName(it.className, false, classLoader)
                type != InputMethodService::class.java && InputMethodService::class.java.isAssignableFrom(type)
            }
            check(inputViews.size == 1) { "IME input view matches=${inputViews.size}" }
            val inputView = inputViews.single()
            val service = Class.forName(inputView.className, false, classLoader)
            // 旧版由输入视图回调直接调用以输入法服务为参数的容器构造器。
            val containers = inputView.invokes.filter {
                it.name == "<init>" && it.paramTypeNames == listOf(service.name)
            }.map { Class.forName(it.className, false, classLoader) }
                .filter { it != FrameLayout::class.java && FrameLayout::class.java.isAssignableFrom(it) }
                .distinct()
                .ifEmpty {
                    // 21788 内联了两个容器的构造器，直接初始化字段。只选负责触摸分发的内层。
                    inputView.usingFields.asSequence()
                        .filter { it.usingType == FieldUsingType.Write }
                        .map { it.field.className }
                        .distinct()
                        .map { Class.forName(it, false, classLoader) }
                        .filter { ImeTargets.isTouchContainer(service, it) }
                        .toList()
                }
            check(containers.size == 1) { "IME container matches=${containers.size}" }
            ImeTargets.validated(service, containers.single()).also {
                report("DEX_TARGETS_READY service=${it.serviceClass.name} container=${it.containerClass.name}")
            }
        }
    }
}
