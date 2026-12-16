package com.aaris.quran;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** A small illuminated Mushaf. The lens redraws the very same leaves under magnification. */
final class QuranSearchLoader extends View {
    private static final int JADE = 0xff125747, GOLD = 0xffbc8839, INK = 0xff123f37;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path(), glass = new Path();
    private final Shader paper = new LinearGradient(0,0,84,0,
            new int[]{0xffdcc6a1,0xfffff5d9,0xfffffdf1,0xffffefcb},
            new float[]{0,.13f,.55f,1}, Shader.TileMode.CLAMP);
    private final Shader brass = new LinearGradient(-20,-20,18,20,
            new int[]{0xffffe7a4,0xffca8c35,0xffffedb3,0xffa96a1c},null,Shader.TileMode.CLAMP);
    private final Shader halo;
    private final ValueAnimator scan;
    private boolean compact;

    QuranSearchLoader(Context context) {
        this(context,false);
    }

    QuranSearchLoader(Context context, boolean illustration) {
        super(context);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        glass.addCircle(0,0,22,Path.Direction.CW);
        int tint = Glass.appearance.accent & 0xffffff;
        halo = new RadialGradient(0,28,86,0x22000000 | tint,tint,Shader.TileMode.CLAMP);
        if (illustration) {
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            scan = null;
            return;
        }
        setContentDescription("Searching");
        setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        scan = ValueAnimator.ofFloat(0f,1f);
        scan.setDuration(2400);
        scan.setInterpolator(new LinearInterpolator());
        scan.setRepeatCount(ValueAnimator.INFINITE);
        scan.addUpdateListener(frame -> invalidate());
    }

    void setCompact(boolean compact) {
        if (this.compact == compact) return;
        this.compact = compact;
        requestLayout();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int height = Glass.dp(getContext(),compact ? 92 : 208);
        // Keep partial results usable above a keyboard, even in a short landscape window.
        if (MeasureSpec.getMode(heightSpec) == MeasureSpec.AT_MOST) {
            int available = MeasureSpec.getSize(heightSpec);
            height = Math.min(height, compact ? available / 4 : available * 3 / 4);
        }
        setMeasuredDimension(resolveSize(Glass.dp(getContext(),280),widthSpec),resolveSize(height,heightSpec));
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (scan==null) return;
        if (visible && !Glass.appearance.reducedEffects && ValueAnimator.areAnimatorsEnabled()) {
            if (!scan.isStarted()) scan.start();
        } else {
            scan.cancel();
        }
        invalidate();
    }

    @Override protected void onDetachedFromWindow() {
        if (scan!=null) scan.cancel();
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas c) {
        float scale = Math.min(getWidth()/260f,getHeight()/184f);
        boolean moving = scan!=null && scan.isRunning();
        float t = moving ? scan.getAnimatedFraction() : 0;
        // Start mid-lift so short searches see a left-to-right turn without delaying results.
        float turn = moving ? Math.min(1,((t+.10f)%1)/.55f) : 0;
        turn = turn*turn*(3-2*turn);
        double angle = t * Math.PI * 2;
        float x = 46*(float)Math.cos(angle);
        float y = 35 - 10*(float)Math.cos(angle) + 7*(float)Math.sin(angle);
        c.save();
        c.translate(getWidth()*.5f,getHeight()*.5f-32*scale);
        c.scale(scale,scale);
        fill(0xffffffff); paint.setShader(halo);
        c.drawCircle(0,28,86,paint);
        paint.setShader(null);
        fill(0x130f362f); c.drawOval(-95,81,95,97,paint);
        fill(0x170f362f); c.drawOval(-76,83,76,93,paint);
        sparkle(c,-104,4,5); sparkle(c,103,39,4); sparkle(c,85,-27,6);
        sparkle(c,-69,-36,3); sparkle(c,-95,57,2.5f);
        book(c,turn);
        if (scan==null) { c.restore(); return; }
        c.translate(x,y);
        c.rotate(44);
        stroke(0x38142d23,13); c.drawLine(3,27,3,60,paint);
        stroke(INK,12); c.drawLine(0,29,0,61,paint);
        stroke(JADE,8); c.drawLine(0,30,0,60,paint);
        stroke(0x7ad6eee0,1.4f); c.drawLine(-3,42,-3,60,paint);
        fill(GOLD); c.drawRoundRect(-4,25,4,36,2,2,paint);
        fill(0xffffd579); c.drawRoundRect(-6,33,6,37,2,2,paint);
        c.drawRoundRect(-5,60,5,63,1,1,paint);
        c.rotate(-44);
        fill(0x452d271e); c.drawCircle(1,3,29,paint);
        fill(INK); c.drawCircle(0,0,28,paint);
        fill(0xffffffff); paint.setShader(brass); c.drawCircle(0,0,26.5f,paint);
        stroke(INK,2.4f); c.drawCircle(0,0,22.8f,paint);
        c.save();
        c.clipPath(glass);
        c.scale(1.58f,1.58f);
        c.translate(-x,-y);
        book(c,turn);
        c.restore();
        fill(0x263dbdaa); c.drawCircle(0,0,22,paint);
        stroke(0xdfffffff,3); c.drawArc(-17,-17,17,17,198,49,false,paint);
        stroke(0x9bffffff,1.6f); c.drawArc(-18,-18,18,18,23,29,false,paint);
        c.restore();
    }

    private void book(Canvas c,float turn) {
        for (int side=-1;side<=1;side+=2) {
            c.save();
            c.scale(side,1);
            // Leather, gilded page edges, then the visible page on each side of the fold.
            c.save();
            c.translate(0,11); c.scale(1.09f,1);
            leaf(c,INK,0); outline(c,0xffd9a855,1.4f);
            c.restore();
            c.save();
            c.translate(0,7); c.scale(1.045f,1);
            leaf(c,0xffedd19e,0); outline(c,0xff95723a,1);
            c.translate(0,-3); leaf(c,0xffffedc8,0); outline(c,0xffceaa70,1);
            c.restore();
            page(c);
            c.restore();
        }
        fill(0xffb75839);
        path.rewind(); path.moveTo(-59,69); path.lineTo(-48,68);
        path.lineTo(-48,95); path.lineTo(-54,90); path.lineTo(-59,95); path.close();
        c.drawPath(path,paint);
        if (turn>0 && turn<1) {
            float width = -(float)Math.cos(Math.PI*turn);
            float lift = (float)Math.sin(Math.PI*turn);
            c.save();
            c.scale(width,1);
            leaf(c,0x242e2612,4);
            c.restore();
            c.save();
            c.scale(width,1);
            c.skew(0,-.48f*lift);
            page(c);
            c.restore();
        }
    }

    private void leaf(Canvas c,int color,float offset) {
        path.rewind();
        path.moveTo(0,offset);
        path.cubicTo(23,-15+offset,55,-17+offset,84,-9+offset);
        path.lineTo(84,70+offset);
        path.cubicTo(54,62+offset,23,65+offset,0,79+offset);
        path.close();
        if (color==0) { fill(0xffffffff); paint.setShader(paper); }
        else fill(color);
        c.drawPath(path,paint);
    }

    private void page(Canvas c) {
        leaf(c,0,0); outline(c,0xffab8549,1.15f);
        // Ornamental rules and verse stops only. No imitation Arabic or quoted text.
        path.rewind(); path.moveTo(7,3); path.quadTo(36,-12,77,-4);
        path.lineTo(77,63); path.quadTo(36,55,7,70); path.close();
        outline(c,GOLD,1.4f);
        for (int i=0;i<6;i++) {
            float y=9+i*9;
            stroke(i==0?GOLD:0xff52766a,i==0?3:2.2f);
            path.rewind(); path.moveTo(15,y);
            path.quadTo(39,y-10,70,y-5); c.drawPath(path,paint);
            if (i==0) {
                c.save();
                c.translate(43,2.5f);
                fill(0xfffbe6af); c.drawCircle(0,0,6,paint);
                stroke(GOLD,1.2f); c.drawRect(-3.5f,-3.5f,3.5f,3.5f,paint);
                c.rotate(45); c.drawRect(-3.5f,-3.5f,3.5f,3.5f,paint);
                fill(JADE); c.drawCircle(0,0,2.2f,paint);
                c.restore();
            } else if (i==2 || i==4) {
                float stop=i==2?48:28;
                float top=i==2?y-6.6f:y-3.9f;
                fill(0xfffff6df); c.drawCircle(stop,top,4.6f,paint);
                stroke(GOLD,1.4f); c.drawCircle(stop,top,3,paint);
                fill(INK); c.drawCircle(stop,top,1,paint);
            }
        }
    }

    private void sparkle(Canvas c,float x,float y,float r) {
        path.rewind(); path.moveTo(x,y-r);
        path.quadTo(x,y,x+r,y); path.quadTo(x,y,x,y+r);
        path.quadTo(x,y,x-r,y); path.quadTo(x,y,x,y-r);
        fill(GOLD); c.drawPath(path,paint);
    }

    private void fill(int color) {
        paint.setShader(null); paint.setStyle(Paint.Style.FILL); paint.setColor(color);
    }
    private void stroke(int color,float width) {
        fill(color); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(width);
    }
    private void outline(Canvas c,int color,float width) {
        stroke(color,width); c.drawPath(path,paint);
    }
}
