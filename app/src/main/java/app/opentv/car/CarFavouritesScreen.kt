/*
 * This file is part of TV Livre, based on OpenTV.
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.lifecycleScope
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.shownName
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** First screen in the car: the favourites (★), one row each. */
class CarFavouritesScreen(carContext: CarContext) : Screen(carContext) {

    private var favourites: List<Channel>? = null

    init {
        lifecycleScope.launch {
            favourites = runCatching {
                ServiceLocator.get(carContext).catalogRepository.observeFavouriteChannels().first()
                    .filter { !it.hidden }
            }.getOrDefault(emptyList())
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val list = favourites
        val builder = ListTemplate.Builder()
            .setTitle("TV Livre · Favoritos")
            .setHeaderAction(Action.APP_ICON)
        if (list == null) return builder.setLoading(true).build()

        val limit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(6)
        val items = ItemList.Builder()
        if (list.isEmpty()) {
            items.setNoItemsMessage("Sem favoritos. Marca canais com ★ no telemóvel.")
        } else {
            list.take(limit).forEachIndexed { index, channel ->
                items.addItem(
                    Row.Builder()
                        .setTitle(channel.shownName)
                        .setOnClickListener {
                            screenManager.push(CarPlayerScreen(carContext, list, index))
                        }
                        .build(),
                )
            }
        }
        return builder.setSingleList(items.build()).build()
    }
}
