package dev.winghand.app.wechat

import dev.winghand.app.channel.PreparedInboundImage
import dev.winghand.app.channel.prepareInboundImage
import dev.winghand.app.core.cap.wechat.WechatDownloadedImage

internal fun prepareWechatImage(image: WechatDownloadedImage): PreparedWechatImage =
    prepareInboundImage(image.bytes, image.extension)
