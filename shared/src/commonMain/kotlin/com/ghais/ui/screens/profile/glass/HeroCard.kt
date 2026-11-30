package com.ghais.ui.screens.profile.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ghais.ui.components.noir.IconWell
import com.ghais.ui.components.noir.noirClickable
import com.ghais.ui.components.noir.topSpecular
import com.ghais.ui.theme.GhaisNoir
import com.ghais.ui.theme.GhaisShapes

/**
 * Profile identity and optional account action. Guests can log in directly
 * from the identity card; signed-in users can sign out from the same place.
 */
@Composable
fun ProfileIdentityPill(
    displayName: String,
    email: String?,
    isGuest: Boolean,
    onClick: (() -> Unit)? = null,
    onEdit: (() -> Unit)? = null
) {
    val subtitle = if (isGuest) "Guest mode" else email?.takeIf { it.isNotBlank() } ?: "Signed in"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(GhaisNoir.cardFill(), GhaisShapes.row)
            .border(1.dp, GhaisNoir.BorderCard, GhaisShapes.row)
            .topSpecular(inset = 22.dp)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (displayName.isBlank()) {
            IconWell(icon = Icons.Default.Person, size = 52.dp, iconSize = 26.dp)
        } else {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .background(GhaisNoir.wellFill(), GhaisShapes.well)
                    .border(1.dp, GhaisNoir.BorderCard, GhaisShapes.well),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = displayName.first().uppercase(),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = GhaisNoir.TextPrimary
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f).then(
            if (onEdit != null) Modifier.heightIn(min = 48.dp).clickable(
                role = Role.Button, onClickLabel = "Edit profile", onClick = onEdit
            ) else Modifier
        )) {
            Text(
                text = displayName.ifBlank { "Guest" },
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = GhaisNoir.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                fontWeight = FontWeight.Normal,
                color = GhaisNoir.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (onClick != null) {
            Spacer(modifier = Modifier.width(8.dp))

            // Reuse the card's chrome action treatment with a full touch target.
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics { role = Role.Button }
                    .background(GhaisNoir.chromeFill(), GhaisShapes.pill)
                    .border(1.dp, GhaisNoir.BorderCard, GhaisShapes.pill)
                    .noirClickable(onClick)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isGuest) "Log in" else "Sign out",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = GhaisNoir.OnChrome
                )
            }
        }
    }
}

