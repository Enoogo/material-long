package com.enoogo.materiallong.ui.common

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

@Composable
fun MaterialLongPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    Button(onClick, modifier.heightIn(min = 56.dp), enabled,
        shape = androidx.compose.foundation.shape.CircleShape, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        content = content)
}

@Composable
fun MaterialLongToolAction(label: String, @DrawableRes icon: Int, onClick: () -> Unit, enabled: Boolean = true) {
    TextButton(onClick, Modifier.width(64.dp).heightIn(min = 56.dp), enabled,
        shape = MaterialTheme.shapes.large, contentPadding = PaddingValues(4.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(painterResource(icon), null, Modifier.size(24.dp))
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}
