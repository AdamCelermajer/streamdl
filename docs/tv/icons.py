import re,sys
src,out=sys.argv[1:3]
s=open(src,encoding='utf-8').read()
# material name -> house icon
M={'Person':'person','LiveTv':'live','MusicNote':'music','Radio':'radio','Stop':None,'ArrowDropDown':'down','FolderOpen':'folder','Add':'plus','ArrowBack':None,'ArrowDownward':'download','Audiotrack':'audio','Star':'star','Check':'check','CheckCircle':'watchedOn','CheckCircleOutline':'watched','Close':'close','CloudOff':'offline','DeleteOutline':'trash','Download':'download','DownloadDone':'check','ErrorOutline':'warning','Explore':None,'Extension':'addon','Forward10':'forward10','Home':None,'KeyboardArrowRight':'right','List':'episodes','Movie':'film','OpenInNew':'external','Pause':'pause','PlayArrow':'play','Refresh':'retry','Replay10':'back10','Schedule':'clock','Search':'search','Settings':'settings','Speed':'speed','Subtitles':'subtitles','VideoLibrary':'library','MoreVert':'more','SkipNext':'next','VolumeUp':'audio'}
icons={}
for name,body in re.findall(r'<symbol id="i-([\w-]+)"[^>]*>(.*?)</symbol>',s,re.S):
    parts=[];flip=0
    for t in re.finditer(r'<g ([^>]*)>|</g>|<path ([^>]*?)/?>',body):
        if t.group(0).startswith('</g'): flip-=1; parts.append('}'); continue
        if t.group(1) is not None:
            tr=re.search(r'transform="([^"]*)"',t.group(1)).group(1)
            m=re.match(r'matrix\(-1[ ,]0[ ,]0[ ,]1[ ,]24[ ,]0\)',tr); assert m,(name,tr)
            parts.append('mirrored {'); flip+=1; continue
        a=dict(re.findall(r'([\w-]+)="([^"]*)"',t.group(2)))
        w=a.get('stroke-width') if a.get('stroke','none')!='none' else None
        parts.append(f'piece("{a["d"]}", {"true" if a.get("fill","currentColor")!="none" else "false"}, {float(w) if w else 0}f, {float(a.get("opacity",a.get("fill-opacity",1)))}f'+(', true' if a.get('fill-rule')=='evenodd' else '')+')')
    assert not re.search(r'<(?!g |/g|path )',body),(name,body[:200])
    icons[name.replace('-','_')]=parts
K=[]
for n,p in icons.items():
    K.append(f'    val {n if n not in("in","is") else n+"_"}: ImageVector by lazy {{ drawn("{n}") {{ '+'; '.join(p).replace('{; ','{ ').replace('; }',' }')+' } }')
used=[(m,h) for m,h in M.items() if h in icons]
print(len(icons),'icons; not there yet:',[h for h in M.values() if h and h not in icons])
open(out,'w',encoding='utf-8',newline='\n').write('''package dev.streamdl.app.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp

// Made from docs/tv/icons.svg by docs/tv/icons.py: change the drawing, not this file.

private fun drawn(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
    ImageVector.Builder("House.$name", 24.dp, 24.dp, 24f, 24f).apply(block).build()

private fun ImageVector.Builder.piece(data: String, solid: Boolean, line: Float, alpha: Float, holes: Boolean = false) {
    val ink = SolidColor(Color.Black)
    addPath(
        addPathNodes(data), fill = if (solid) ink else null, fillAlpha = alpha, stroke = if (line > 0f) ink else null, strokeAlpha = alpha,
        strokeLineWidth = line, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        pathFillType = if (holes) PathFillType.EvenOdd else PathFillType.NonZero,
    )
}

private inline fun ImageVector.Builder.mirrored(block: ImageVector.Builder.() -> Unit) {
    group(scaleX = -1f, pivotX = 12f) { block() }
}

/** The television's own icons, one family: two units of line on a grid of 24, round ends. */
object House {
'''+'\n'.join(K)+'''

    /** In place of Material's, by its name there; null: that one has no counterpart. */
    internal fun insteadOf(name: String): ImageVector? = when (name.substringAfterLast('.')) {
'''+'\n'.join(f'        "{m}" -> {h}' for m,h in used)+'''
        else -> null
    }
}
''')
