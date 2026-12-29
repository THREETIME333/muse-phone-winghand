package dev.winghand.app.cap.sandbox

import dev.winghand.app.core.workspace.NioFdSys
import dev.winghand.app.core.workspace.WorkspaceFileGate

/** JVM 测试里的关口(按路径的近似;手机上是 AndroidFdSys.gate)。 */
internal val JVM_GATE = WorkspaceFileGate(NioFdSys)
