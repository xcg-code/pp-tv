package com.xcgcode.pptv.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xcgcode.pptv.R
import kotlinx.coroutines.delay

/**
 * 方案 B（暖光温馨家庭风）100% 原生 GPU 4K 矢量开屏页：
 * - 背景采用多层 GPU 矢量极光光波与暖霞渐变，在 4K(3840x2160)/8K 电视上零锯齿、零压缩噪点；
 * - 前景矢量电视图标与「皮皮家族」暖桃金大字实时按物理分辨率渲染，锐利通透；
 * - 最多展示 2 秒后平滑淡出进入频道页（按遥控器任意键可提前跳过），同时后台并发预播首台。
 */
@Composable
fun SplashOverlay(
    visible: Boolean,
    onFinish: () -> Unit
) {
    var secondsLeft by remember { mutableIntStateOf(2) }
    var animateIn by remember { mutableStateOf(false) }

    val contentScale by animateFloatAsState(
        targetValue = if (animateIn) 1f else 0.94f,
        animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
        label = "splash_scale"
    )
    val contentAlpha by animateFloatAsState(
        targetValue = if (animateIn) 1f else 0f,
        animationSpec = tween(durationMillis = 400, easing = FastOutSlowInEasing),
        label = "splash_alpha"
    )

    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        animateIn = true
        delay(1000L)
        secondsLeft = 1
        delay(1000L)
        onFinish()
    }

    AnimatedVisibility(
        visible = visible,
        exit = fadeOut(animationSpec = tween(durationMillis = 360))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable { onFinish() }
        ) {
            // 1. 4K 原生 GPU 绘制：暗紫暖霞极光氛围背景
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

                // 深紫红暮色底图
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color(0xFF190C24),
                            Color(0xFF281126),
                            Color(0xFF13091B),
                            Color(0xFF0A0612)
                        ),
                        start = Offset(0f, 0f),
                        end = Offset(w, h)
                    )
                )

                // 右上暖琥珀-玫瑰极光大光晕
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0x66F59E6C),
                            Color(0x38D95F76),
                            Color.Transparent
                        ),
                        center = Offset(w * 0.84f, h * 0.24f),
                        radius = w * 0.48f
                    ),
                    radius = w * 0.48f,
                    center = Offset(w * 0.84f, h * 0.24f)
                )

                // 右中偏上暖金极光丝带光斑
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0x52FDBA74),
                            Color(0x22BE3B6E),
                            Color.Transparent
                        ),
                        center = Offset(w * 0.68f, h * 0.36f),
                        radius = w * 0.32f
                    ),
                    radius = w * 0.32f,
                    center = Offset(w * 0.68f, h * 0.36f)
                )

                // 左下暖珊瑚霞光波
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0x5CE07A6A),
                            Color(0x30A8385D),
                            Color.Transparent
                        ),
                        center = Offset(w * 0.16f, h * 0.78f),
                        radius = w * 0.44f
                    ),
                    radius = w * 0.44f,
                    center = Offset(w * 0.16f, h * 0.78f)
                )

                // 中心柔暖背光，烘托主体大字
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0x2EFBD3A8),
                            Color(0x149D3C63),
                            Color.Transparent
                        ),
                        center = Offset(w * 0.50f, h * 0.48f),
                        radius = w * 0.36f
                    ),
                    radius = w * 0.36f,
                    center = Offset(w * 0.50f, h * 0.48f)
                )
            }

            // 2. 右上角动态倒计时跳过胶囊
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 32.dp, end = 40.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0x4D23142C))
                    .border(1.dp, Color(0x59FFD8B5), RoundedCornerShape(50))
                    .clickable { onFinish() }
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "跳过 ${secondsLeft}s",
                    color = Color(0xFFFFEFE0),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.sp
                )
            }

            // 3. 居中 4K 矢量锐利图标 + 「皮皮家族」暖桃金大字 + 副标
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .scale(contentScale)
                    .alpha(contentAlpha)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(120.dp)
                        .background(
                            Brush.radialGradient(
                                listOf(Color(0x4AFDBA74), Color.Transparent)
                            )
                        )
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_splash_tv),
                        contentDescription = "皮皮家族",
                        modifier = Modifier.size(92.dp)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "皮皮家族",
                    style = TextStyle(
                        fontSize = 74.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 10.sp,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color(0xFFFFFDF9),
                                Color(0xFFFFE5C7),
                                Color(0xFFF6B784)
                            )
                        ),
                        shadow = Shadow(
                            color = Color(0x90F49D6E),
                            offset = Offset(0f, 4f),
                            blurRadius = 28f
                        )
                    )
                )

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = "全家人的专属电视",
                    style = TextStyle(
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Normal,
                        letterSpacing = 8.sp,
                        color = Color(0xFFEDC9A9),
                        shadow = Shadow(
                            color = Color(0x66000000),
                            offset = Offset(0f, 2f),
                            blurRadius = 10f
                        )
                    )
                )
            }
        }
    }
}
