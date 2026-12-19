package com.enoogo.materiallong.ui.main.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.enoogo.materiallong.R
import com.enoogo.materiallong.ui.common.uiText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainTopBar(onShowAbout: () -> Unit, modifier: Modifier = Modifier, onAddTile: (() -> Unit)? = null) {
    TopAppBar(
        modifier = modifier,
        title = { Text(stringResource(R.string.app_name)) },
        navigationIcon = { BrandMark(Modifier.padding(start = 12.dp, end = 8.dp).size(36.dp)) },
        actions = {
            if (onAddTile != null) {
                IconButton(onClick = onAddTile) {
                    Icon(painterResource(R.drawable.ic_quick_settings), uiText("添加快捷设置磁贴", "Add Quick Settings tile"))
                }
            }
            IconButton(onClick = onShowAbout) {
                Icon(painterResource(R.drawable.ic_help), uiText("帮助", "Help"))
            }
        }
    )
}

@Composable
internal fun BrandMark(modifier: Modifier) {
    androidx.compose.foundation.Image(painterResource(R.drawable.ic_logo), null, modifier)
}

@Composable
fun MainHeader(modifier: Modifier = Modifier, onShowAbout: () -> Unit = {}) {
    MainTopBar(onShowAbout, modifier)
}
