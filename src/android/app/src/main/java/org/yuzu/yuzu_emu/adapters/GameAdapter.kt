// SPDX-FileCopyrightText: Copyright 2025 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.adapters

import org.yuzu.yuzu_emu.utils.SakuraDialogs

import android.content.DialogInterface
import android.text.Html
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.findNavController
import androidx.preference.PreferenceManager
import androidx.viewbinding.ViewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.yuzu.yuzu_emu.HomeNavigationDirections
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.YuzuApplication
import org.yuzu.yuzu_emu.fragments.GameContextMenuFragment
import org.yuzu.yuzu_emu.databinding.CardGameListBinding
import org.yuzu.yuzu_emu.databinding.CardGameGridBinding
import org.yuzu.yuzu_emu.databinding.CardGameCarouselBinding
import org.yuzu.yuzu_emu.databinding.CardGameCinemaBinding
import org.yuzu.yuzu_emu.model.Game
import org.yuzu.yuzu_emu.model.GamesViewModel
import org.yuzu.yuzu_emu.utils.GameIconUtils
import org.yuzu.yuzu_emu.utils.LibraryAppearance
import org.yuzu.yuzu_emu.utils.PrivateGames
import org.yuzu.yuzu_emu.utils.SuyuMotion
import org.yuzu.yuzu_emu.utils.UiLayout
import org.yuzu.yuzu_emu.utils.ViewUtils.marquee
import org.yuzu.yuzu_emu.viewholder.AbstractViewHolder
import androidx.core.net.toUri
import androidx.core.content.edit
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.shape.ShapeAppearanceModel
import java.io.File
import org.yuzu.yuzu_emu.NativeLibrary
import org.yuzu.yuzu_emu.databinding.CardGameGridCompactBinding
import org.yuzu.yuzu_emu.databinding.CardGameLandscapeShowcaseBinding
import org.yuzu.yuzu_emu.features.settings.model.BooleanSetting
import org.yuzu.yuzu_emu.features.settings.model.Settings
import org.yuzu.yuzu_emu.views.CarouselRecyclerView
import org.yuzu.yuzu_emu.utils.DirectoryInitialization

class GameAdapter(private val activity: AppCompatActivity) :
    AbstractDiffAdapter<Game, GameAdapter.GameViewHolder>(exact = false) {

    companion object {
        const val VIEW_TYPE_GRID = 0
        const val VIEW_TYPE_GRID_COMPACT = 1
        const val VIEW_TYPE_LIST = 2
        const val VIEW_TYPE_CAROUSEL = 3
        const val VIEW_TYPE_CINEMA = 4
        const val VIEW_TYPE_LANDSCAPE_SHOWCASE = 5
    }

    private var viewType = 0

    /** The card whose options sheet is open; drawn with the selected card colours. */
    private var selectedGamePath: String? = null

    fun setViewType(type: Int) {
        viewType = type
        notifyDataSetChanged()
    }

    fun setSelectedGame(path: String?) {
        if (selectedGamePath == path) return
        selectedGamePath = path
        notifyDataSetChanged()
    }

    public var cardSize: Int = 0
        private set

    /**
     * Keeps the artwork's corner radius matched to its card, whatever layout preset is active
     * (UiLayout.applyToCard rewrites the card radius at bind time). [topOnly] rounds only the top
     * corners for artwork that sits flush against the top of a card whose label is underneath.
     */
    /**
     * Applies the user's library customization to a card and returns the final radius: an
     * optional corner override on top of the UiLayout preset, before the artwork is synced.
     */
    private fun applyLibraryAppearance(card: com.google.android.material.card.MaterialCardView): Float {
        val overrideDp = LibraryAppearance.cardCornerDp(card.context)
        if (overrideDp > 0) {
            card.radius = overrideDp * card.resources.displayMetrics.density
        }
        return card.radius
    }

    /**
     * Gives the card whose options sheet is open a pressed/selected treatment. Must run after
     * [UiLayout.applyToCard] so an outlined preset does not immediately erase the selection.
     */
    private fun applySelection(
        card: com.google.android.material.card.MaterialCardView,
        selected: Boolean
    ) {
        card.isSelected = selected
        if (!selected) return
        val layout = UiLayout.current(card.context)
        card.setCardBackgroundColor(layout.cardFill(card.context, true))
        card.strokeWidth = (2 * card.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        card.strokeColor = layout.cardStroke(card.context, true)
    }

    /**
     * Applies the user's artwork shape to a ratio-constrained artwork. [defaultRatio] is the
     * view's own XML ratio, used when the customization is set to "per view".
     */
    private fun applyArtworkAspect(image: ShapeableImageView, defaultRatio: String) {
        val ratio = when (LibraryAppearance.artworkAspect(image.context)) {
            1 -> "1:1"
            2 -> "3:2"
            3 -> "2:3"
            else -> defaultRatio
        }
        (image.layoutParams as? androidx.constraintlayout.widget.ConstraintLayout.LayoutParams)
            ?.dimensionRatio = ratio
    }

    private fun syncArtworkShape(image: ShapeableImageView, cardRadiusPx: Float, topOnly: Boolean) {
        val radius = cardRadiusPx.coerceAtLeast(0f)
        image.shapeAppearanceModel = ShapeAppearanceModel.builder().apply {
            setTopLeftCornerSize(radius)
            setTopRightCornerSize(radius)
            if (topOnly) {
                setBottomLeftCornerSize(0f)
                setBottomRightCornerSize(0f)
            } else {
                setBottomLeftCornerSize(radius)
                setBottomRightCornerSize(radius)
            }
        }.build()
    }

    fun setCardSize(size: Int) {
        if (cardSize != size && size > 0) {
            cardSize = size
            notifyDataSetChanged()
        }
    }

    override fun getItemViewType(position: Int): Int = viewType

    override fun onBindViewHolder(holder: GameViewHolder, position: Int) {
        super.onBindViewHolder(holder, position)
        when (getItemViewType(position)) {
            VIEW_TYPE_LIST -> {
                val listBinding = holder.binding as CardGameListBinding
                listBinding.cardGameList.scaleX = 1f
                listBinding.cardGameList.scaleY = 1f
                listBinding.cardGameList.alpha = 1f
                // Reset layout params to XML defaults
                listBinding.root.layoutParams.width = ViewGroup.LayoutParams.MATCH_PARENT
                listBinding.root.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
            }

            VIEW_TYPE_GRID -> {
                val gridBinding = holder.binding as CardGameGridBinding
                gridBinding.cardGameGrid.scaleX = 1f
                gridBinding.cardGameGrid.scaleY = 1f
                gridBinding.cardGameGrid.alpha = 1f
                // Reset layout params to XML defaults
                gridBinding.root.layoutParams.width = ViewGroup.LayoutParams.MATCH_PARENT
                gridBinding.root.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
            }

            VIEW_TYPE_GRID_COMPACT -> {
                val gridCompactBinding = holder.binding as CardGameGridCompactBinding
                gridCompactBinding.cardGameGridCompact.scaleX = 1f
                gridCompactBinding.cardGameGridCompact.scaleY = 1f
                gridCompactBinding.cardGameGridCompact.alpha = 1f
                // Reset layout params to XML defaults (same as normal grid)
                gridCompactBinding.root.layoutParams.width = ViewGroup.LayoutParams.MATCH_PARENT
                gridCompactBinding.root.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
            }

            VIEW_TYPE_CAROUSEL -> {
                val carouselBinding = holder.binding as CardGameCarouselBinding
                // soothens transient flickering
                carouselBinding.cardGameCarousel.scaleY = 0f
                carouselBinding.cardGameCarousel.alpha = 0f
            }

            VIEW_TYPE_CINEMA -> {
                val cinemaBinding = holder.binding as CardGameCinemaBinding
                cinemaBinding.cardGameCinema.scaleX = 1f
                cinemaBinding.cardGameCinema.scaleY = 1f
                cinemaBinding.cardGameCinema.alpha = 1f
            }

            VIEW_TYPE_LANDSCAPE_SHOWCASE -> {
                val showcaseBinding = holder.binding as CardGameLandscapeShowcaseBinding
                showcaseBinding.cardGameLandscapeShowcase.scaleX = 1f
                showcaseBinding.cardGameLandscapeShowcase.scaleY = 1f
                showcaseBinding.cardGameLandscapeShowcase.alpha = 1f
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GameViewHolder {
        val binding = when (viewType) {
            VIEW_TYPE_LIST -> CardGameListBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )

            VIEW_TYPE_GRID -> CardGameGridBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )

            VIEW_TYPE_GRID_COMPACT -> CardGameGridCompactBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )

            VIEW_TYPE_CAROUSEL -> CardGameCarouselBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )

            VIEW_TYPE_CINEMA -> CardGameCinemaBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )

            VIEW_TYPE_LANDSCAPE_SHOWCASE -> CardGameLandscapeShowcaseBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )

            else -> throw IllegalArgumentException("Invalid view type")
        }
        return GameViewHolder(binding, viewType)
    }

    inner class GameViewHolder(
        internal val binding: ViewBinding,
        private val viewType: Int
    ) : AbstractViewHolder<Game>(binding) {

        override fun bind(model: Game) {
            when (viewType) {
                VIEW_TYPE_LIST -> bindListView(model)
                VIEW_TYPE_GRID -> bindGridView(model)
                VIEW_TYPE_CAROUSEL -> bindCarouselView(model)
                VIEW_TYPE_GRID_COMPACT -> bindGridCompactView(model)
                VIEW_TYPE_CINEMA -> bindCinemaView(model)
                VIEW_TYPE_LANDSCAPE_SHOWCASE -> bindLandscapeShowcaseView(model)
            }
        }

        private fun bindListView(model: Game) {
            val listBinding = binding as CardGameListBinding

            listBinding.imageGameScreen.scaleType = ImageView.ScaleType.CENTER_CROP
            GameIconUtils.loadGameIcon(model, listBinding.imageGameScreen)

            listBinding.textGameTitle.text = model.title.replace("[\\t\\n\\r]+".toRegex(), " ")
            listBinding.textGameDeveloper.text = model.developer

            // Library appearance: titles are optional, the artwork can carry the shelf on its own.
            val titlesVisible = !BooleanSetting.HIDE_GAME_TITLES.getBoolean()
            listBinding.textGameTitle.visibility = if (titlesVisible) View.VISIBLE else View.GONE
            listBinding.textGameDeveloper.visibility = if (titlesVisible) View.VISIBLE else View.GONE

            listBinding.textGameTitle.marquee()
            UiLayout.current(listBinding.root.context).applyToCard(listBinding.cardGameList)
            syncArtworkShape(
                listBinding.imageGameScreen,
                applyLibraryAppearance(listBinding.cardGameList),
                topOnly = false
            )
            listBinding.imageGameScreen.contentDescription =
                listBinding.root.context.getString(R.string.game_image_desc, model.title)
            listBinding.cardGameList.setOnClickListener { onClick(model) }
            listBinding.cardGameList.setOnLongClickListener { onLongClick(model) }
            SuyuMotion.installPressFeedback(listBinding.cardGameList)

            // Reset layout params to XML defaults
            listBinding.root.layoutParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            listBinding.root.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
        }

        private fun bindGridView(model: Game) {
            val gridBinding = binding as CardGameGridBinding

            gridBinding.imageGameScreen.scaleType = ImageView.ScaleType.CENTER_CROP
            GameIconUtils.loadGameIcon(model, gridBinding.imageGameScreen)

            gridBinding.textGameTitle.text = model.title.replace("[\\t\\n\\r]+".toRegex(), " ")
            gridBinding.textGameTitle.visibility =
                if (BooleanSetting.HIDE_GAME_TITLES.getBoolean()) View.GONE else View.VISIBLE

            UiLayout.current(gridBinding.root.context).applyToCard(gridBinding.cardGameGrid)
            applySelection(gridBinding.cardGameGrid, model.path == selectedGamePath)
            applyArtworkAspect(gridBinding.imageGameScreen, defaultRatio = "1:1")
            syncArtworkShape(
                gridBinding.imageGameScreen,
                applyLibraryAppearance(gridBinding.cardGameGrid),
                topOnly = true
            )
            gridBinding.imageGameScreen.contentDescription =
                gridBinding.root.context.getString(R.string.game_image_desc, model.title)
            gridBinding.cardGameGrid.setOnClickListener { onClick(model) }
            SuyuMotion.installPressFeedback(gridBinding.cardGameGrid)
            gridBinding.cardGameGrid.setOnLongClickListener { onLongClick(model) }
            SuyuMotion.installTiltFeedback(gridBinding.cardGameGrid)

            // Reset layout params to XML defaults
            gridBinding.root.layoutParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            gridBinding.root.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
        }

        private fun bindGridCompactView(model: Game) {
            val gridCompactBinding = binding as CardGameGridCompactBinding

            gridCompactBinding.imageGameScreenCompact.scaleType = ImageView.ScaleType.CENTER_CROP
            GameIconUtils.loadGameIcon(model, gridCompactBinding.imageGameScreenCompact)

            gridCompactBinding.textGameTitleCompact.text = model.title.replace("[\\t\\n\\r]+".toRegex(), " ")
            gridCompactBinding.textGameTitleCompact.visibility =
                if (BooleanSetting.HIDE_GAME_TITLES.getBoolean()) View.GONE else View.VISIBLE
            // The scrim only exists to back the overlaid title; with titles hidden it is just a
            // dark band across the artwork.
            gridCompactBinding.gradientOverlayBottom.visibility =
                gridCompactBinding.textGameTitleCompact.visibility

            UiLayout.current(gridCompactBinding.root.context)
                .applyToCard(gridCompactBinding.cardGameGridCompact)
            applySelection(
                gridCompactBinding.cardGameGridCompact,
                model.path == selectedGamePath
            )
            applyArtworkAspect(gridCompactBinding.imageGameScreenCompact, defaultRatio = "3:2")
            syncArtworkShape(
                gridCompactBinding.imageGameScreenCompact,
                applyLibraryAppearance(gridCompactBinding.cardGameGridCompact),
                topOnly = false
            )
            gridCompactBinding.imageGameScreenCompact.contentDescription =
                gridCompactBinding.root.context.getString(R.string.game_image_desc, model.title)
            gridCompactBinding.cardGameGridCompact.setOnClickListener { onClick(model) }
            SuyuMotion.installPressFeedback(gridCompactBinding.cardGameGridCompact)
            gridCompactBinding.cardGameGridCompact.setOnLongClickListener { onLongClick(model) }
            SuyuMotion.installTiltFeedback(gridCompactBinding.cardGameGridCompact)

            // Reset layout params to XML defaults (same as normal grid)
            gridCompactBinding.root.layoutParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            gridCompactBinding.root.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
        }

        private fun bindCinemaView(model: Game) {
            val cinemaBinding = binding as CardGameCinemaBinding

            cinemaBinding.imageGameCinema.scaleType = ImageView.ScaleType.CENTER_CROP
            GameIconUtils.loadGameIcon(model, cinemaBinding.imageGameCinema)

            cinemaBinding.textGameCinemaTitle.text =
                model.title.replace("[\\t\\n\\r]+".toRegex(), " ")
            cinemaBinding.textGameCinemaTitle.visibility =
                if (BooleanSetting.HIDE_GAME_TITLES.getBoolean()) View.GONE else View.VISIBLE

            UiLayout.current(cinemaBinding.root.context).applyToCard(cinemaBinding.cardGameCinema)
            syncArtworkShape(
                cinemaBinding.imageGameCinema,
                applyLibraryAppearance(cinemaBinding.cardGameCinema),
                topOnly = true
            )
            cinemaBinding.imageGameCinema.contentDescription =
                cinemaBinding.root.context.getString(R.string.game_image_desc, model.title)
            cinemaBinding.cardGameCinema.setOnClickListener { onClick(model) }
            SuyuMotion.installPressFeedback(cinemaBinding.cardGameCinema)
            SuyuMotion.installTiltFeedback(cinemaBinding.cardGameCinema)
            cinemaBinding.cardGameCinema.setOnLongClickListener { onLongClick(model) }
            SuyuMotion.installTiltFeedback(cinemaBinding.cardGameCinema)
        }

        private fun bindLandscapeShowcaseView(model: Game) {
            val showcaseBinding = binding as CardGameLandscapeShowcaseBinding
            showcaseBinding.imageGameLandscapeShowcase.scaleType = ImageView.ScaleType.CENTER_CROP
            GameIconUtils.loadGameIcon(model, showcaseBinding.imageGameLandscapeShowcase)
            showcaseBinding.textGameLandscapeShowcaseTitle.text =
                model.title.replace("[\\t\\n\\r]+".toRegex(), " ")
            showcaseBinding.textGameLandscapeShowcaseTitle.visibility =
                if (BooleanSetting.HIDE_GAME_TITLES.getBoolean()) View.GONE else View.VISIBLE
            showcaseBinding.imageGameLandscapeShowcase.contentDescription =
                binding.root.context.getString(R.string.game_image_desc, model.title)
            UiLayout.current(showcaseBinding.root.context)
                .applyToCard(showcaseBinding.cardGameLandscapeShowcase)
            syncArtworkShape(
                showcaseBinding.imageGameLandscapeShowcase,
                applyLibraryAppearance(showcaseBinding.cardGameLandscapeShowcase),
                topOnly = true
            )
            showcaseBinding.cardGameLandscapeShowcase.setOnClickListener { onClick(model) }
            SuyuMotion.installPressFeedback(showcaseBinding.cardGameLandscapeShowcase)
            SuyuMotion.installTiltFeedback(showcaseBinding.cardGameLandscapeShowcase)
            showcaseBinding.cardGameLandscapeShowcase.setOnLongClickListener { onLongClick(model) }
            SuyuMotion.installTiltFeedback(showcaseBinding.cardGameLandscapeShowcase)
        }

        private fun bindCarouselView(model: Game) {
            val carouselBinding = binding as CardGameCarouselBinding

            carouselBinding.imageGameScreen.scaleType = ImageView.ScaleType.CENTER_CROP
            GameIconUtils.loadGameIcon(model, carouselBinding.imageGameScreen)

            carouselBinding.textGameTitle.text = model.title.replace("[\\t\\n\\r]+".toRegex(), " ")
            carouselBinding.textGameTitle.visibility =
                if (BooleanSetting.HIDE_GAME_TITLES.getBoolean()) View.GONE else View.VISIBLE
            UiLayout.current(carouselBinding.root.context)
                .applyToCard(carouselBinding.cardGameCarousel)
            // The artwork is inset by the card's inner padding; keep its radius inside the card's.
            val innerPadding = (carouselBinding.root as? ViewGroup)?.getChildAt(0)?.paddingStart ?: 0
            syncArtworkShape(
                carouselBinding.imageGameScreen,
                applyLibraryAppearance(carouselBinding.cardGameCarousel) - innerPadding,
                topOnly = false
            )
            carouselBinding.cardGameCarousel.setOnClickListener { onClick(model) }
            // No press-scale feedback here on purpose: CarouselRecyclerView owns the card's
            // scale every frame, so a spring would fight the layout's own transform.
            carouselBinding.cardGameCarousel.setOnLongClickListener { onLongClick(model) }
            SuyuMotion.installTiltFeedback(carouselBinding.cardGameCarousel)

            carouselBinding.imageGameScreen.contentDescription =
                binding.root.context.getString(R.string.game_image_desc, model.title)

            // Ensure zero-heighted-full-width cards for carousel
            carouselBinding.root.layoutParams.width = cardSize
        }

        fun onClick(game: Game, recompileGpu: Boolean = false) {
            // DocumentFile.exists() is a SAF binder call; run it on IO so the click
            // listener never blocks the main thread.
            activity.lifecycleScope.launch {
                val gameExists = withContext(Dispatchers.IO) {
                    DocumentFile.fromSingleUri(
                        YuzuApplication.appContext,
                        game.path.toUri()
                    )?.exists() == true
                }

                if (!gameExists) {
                    Toast.makeText(
                        YuzuApplication.appContext,
                        R.string.loader_error_file_not_found,
                        Toast.LENGTH_LONG
                    ).show()

                    ViewModelProvider(activity)[GamesViewModel::class.java].reloadGames(true)
                    return@launch
                }

                continueLaunch(game, recompileGpu)
            }
        }

        private fun continueLaunch(game: Game, recompileGpu: Boolean) {
            val launch: () -> Unit = {
                // Physical confirmation on the way into the game: the launch transition starts on
                // the next frame, so the tap needs its own feedback to feel answered.
                SuyuMotion.performHaptic(binding.root)

                val preferences =
                    PreferenceManager.getDefaultSharedPreferences(YuzuApplication.appContext)
                preferences.edit {
                    putLong(
                        game.keyLastPlayedTime,
                        System.currentTimeMillis()
                    )
                }

                activity.lifecycleScope.launch {
                    // Private games must never advertise themselves on the home screen.
                    if (PrivateGames.isPrivate(YuzuApplication.appContext, game.path)) {
                        return@launch
                    }
                    withContext(Dispatchers.IO) {
                        val shortcut =
                            ShortcutInfoCompat.Builder(YuzuApplication.appContext, game.path)
                                .setShortLabel(game.title)
                                .setIcon(GameIconUtils.getShortcutIcon(activity, game))
                                .setIntent(game.launchIntent)
                                .build()
                        ShortcutManagerCompat.pushDynamicShortcut(
                            YuzuApplication.appContext,
                            shortcut
                        )
                    }
                }

                if (!recompileGpu || queueGpuRecompile(game)) {
                    val action = HomeNavigationDirections.actionGlobalEmulationActivity(game, true)
                    binding.root.findNavController().navigate(action)
                } else {
                    Toast.makeText(
                        activity,
                        R.string.recompile_gpu_queue_failed,
                        Toast.LENGTH_LONG
                    ).show()
                }
            }

            // With fake system software enabled there is nothing to warn about: the applets the
            // title is missing are served by the HLE frontend instead of a guest launch.
            if (NativeLibrary.gameRequiresFirmware(game.programId) &&
                !NativeLibrary.isFirmwareAvailable() &&
                !BooleanSetting.FAKE_SYSTEM_APPLETS.getBoolean()
            ) {
                SakuraDialogs.builder(activity)
                    .setTitle(R.string.loader_requires_firmware)
                    .setMessage(
                        Html.fromHtml(
                            activity.getString(R.string.loader_requires_firmware_description),
                            Html.FROM_HTML_MODE_LEGACY
                        )
                    )
                    .setPositiveButton(android.R.string.ok) { _: DialogInterface?, _: Int ->
                        launch()
                    }
                    .setNegativeButton(android.R.string.cancel) { _, _ -> }
                    .show()
            } else {
                launch()
            }
        }

        fun onLongClick(game: Game): Boolean {
            // Material 3 bottom sheet replaces the bare PopupMenu: labelled action rows with
            // icons, explanations and staggered entrance animation. All actions live in the
            // dialog itself (see GameContextMenuFragment) so the sheet survives rotation.
            setSelectedGame(game.path)
            GameContextMenuFragment.show(
                activity.supportFragmentManager,
                game.path,
                game.title
            )
            return true
        }

        private fun queueGpuRecompile(game: Game): Boolean {
            val cacheDir = File(
                DirectoryInitialization.userDirectory,
                "cache/shader/${game.programIdHex.lowercase()}"
            )
            val marker = File(cacheDir, "force_gpu_recompile.once")
            return runCatching {
                (cacheDir.mkdirs() || cacheDir.isDirectory).also { created ->
                    if (created) marker.writeText("1")
                }
            }.getOrDefault(false)
        }
    }
}
