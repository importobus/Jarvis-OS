package com.jarvis.os.ui.cp07

import kotlin.math.exp
import kotlin.math.abs

/** CP12 embedded eye geometry remains in shader; this JVM controller supplies smooth poses. */
enum class Cp07SocialExpression { NEUTRAL, WARM, ATTENTIVE, URGENT, CONCERNED }

class Cp07EyeMotion {
    data class Pose(val width: Float=1f,val height: Float=1f,val x: Float=0f,val y: Float=0f,
                    val leftTilt: Float=0f,val rightTilt: Float=0f,val asymmetry: Float=0f,val visibility: Float=1f)
    private var current = Pose()
    fun checkpoint(): Pose = current
    fun restore(pose: Pose) { current = pose }
    fun step(state: Cp07SystemState, rms: Float, vx: Float, vy: Float, dt: Float, time: Float, morph: Float, glyph: Float, social: Cp07SocialExpression = Cp07SocialExpression.NEUTRAL,
             touchX: Float = 0f, touchY: Float = 0f): Pose {
        fun clean(v:Float, min:Float, max:Float) = if(v.isFinite()) v.coerceIn(min,max) else 0f.coerceIn(min,max)
        val audio=clean(rms,0f,1f)
        val target=when(state) {
            Cp07SystemState.LISTENING -> Pose(1.04f,1.18f+audio*.12f)
            Cp07SystemState.THINKING -> Pose(.96f,.58f,-.08f,.03f,-.12f,.12f,.13f)
            Cp07SystemState.SPEAKING -> Pose(1f,.90f+audio*.20f)
            Cp07SystemState.APPROVAL -> Pose(1f,1.05f,.07f,0f,-.08f,.08f)
            Cp07SystemState.LOW_BATTERY, Cp07SystemState.THERMAL_GUARD -> Pose(1f,.52f,0f,-.04f,.18f,-.18f)
            Cp07SystemState.REMINDER_ALERT -> Pose(.95f,1.24f)
            Cp07SystemState.SLEEP_TUCKED -> Pose(1f,.06f,0f,-.03f,visibility=.35f)
            Cp07SystemState.OFFLINE_LOCAL -> Pose(1f,.82f)
            Cp07SystemState.XRAY_LENS -> Pose(.92f,1.08f,.05f)
            else -> when(social) {
                Cp07SocialExpression.WARM -> Pose(1.12f,.75f,0f,.025f,-.08f,.08f)
                Cp07SocialExpression.ATTENTIVE -> Pose(.94f,1.08f,0f,.015f)
                Cp07SocialExpression.URGENT -> Pose(1.1f,1.32f,0f,.03f)
                Cp07SocialExpression.CONCERNED -> Pose(1.03f,.72f,0f,-.045f,.12f,-.12f)
                else -> Pose()
            }
        }
        val k=1f-exp(-clean(dt,0f,.1f)*10f)
        fun mix(a:Float,b:Float)=a+(b-a)*k
        val x=clean(target.x+clean(vx,-1f,1f)*.22f+clean(touchX,-1f,1f)*.14f,-.18f,.18f)
        val y=clean(target.y+clean(vy,-1f,1f)*.16f+clean(touchY,-1f,1f)*.10f,-.13f,.13f)
        current=Pose(mix(current.width,target.width),mix(current.height,target.height),
            mix(current.x,x),mix(current.y,y),mix(current.leftTilt,target.leftTilt),mix(current.rightTilt,target.rightTilt),
            mix(current.asymmetry,target.asymmetry),mix(current.visibility,target.visibility))
        // Non-disruptive blink; original question/exclamation glyph owns the surface during morph.
        val clock=clean(time,0f,1e8f)%5.7f
        val blink=if(clock in 4.7f..4.94f) (abs(clock-4.82f)/.12f).coerceIn(.08f,1f) else 1f
        val glyphVisibility=if(glyph==2f||glyph==3f) 1f-clean(morph,0f,1f) else 1f
        return current.copy(height=(current.height*blink).coerceAtLeast(.06f),visibility=current.visibility*glyphVisibility)
    }
}

