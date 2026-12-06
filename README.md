# FarmingPlugs

A Minecraft plugin that was made to allow players to create custom Crops, fish, recipes and items while not having to pay for those expensive plugins that you have to do get to be able to use half the feathers in or planned to be added in this plugin. This plugin is also being made for a Minecraft server that has yet to be made.

This plugin is being made with heavy **help from AI**. If a user has offence to this i would recommencement NOT using the plugin. **NO AI has been used to make ART or stolen ASSCET**

[![OctoCounts](https://api.octocounts.com/badge/Lothcat4-C/farmingplugs/branch/main)](https://octocounts.com/github/Lothcat4-C/farmingplugs/tree/main)


## Feachers

**Current feachers**

- Item adder API
- Crop adder API
- Recipes adder API
- Custom Pot recipes (contained in Recipes)
- Custom Jar recipes (contained in Recipes)
- Custom Cutting Bored recipes (contained in Recipes)
- Cutting boards in any wood type: give an item `tags: [cutting_board]` in items.yml
- Drying rack recipes (contained in Recipes)
- Two block high crops (set `height: 2` in crops.yml)
- Dispensers with bone meal grow custom crops
- Custom fish per biome (fish.yml), each catch with a random length
- Fish index: `/fish index` shows which fish you have and haven't caught, and your longest of each
- Charms (charms.yml) that work anywhere in the inventory: fishing speed, fishing fortune, crop fortune
- Cooking pot menu: right-click a pot to add or take out ingredients, watch it cook and serve it
- Poisons (poisons.yml): hold one in the offhand and right-click to poison the food in your main hand without changing how it looks

**Planed Feachers**
  - (yet to add)

## API

### ITEMS

To create a custom ITEM you need to edit the items.yml file after you have ran the server at lest once. it would be created in the config folder in your server. Each item created need the following indecex to allow them to work any that are not needed will be noted with "(optional)" and once you need will be marked with "(required)".

**Unique item ID: (required)**

A name for the item that can be used to in both around the rest of the plugin but as well as an identifier for systems like the /give command be for the plugin the /give command for plugin items are replace with /moonitem

> [!NOTE]
> The Unique item ID can not contain any CAPS, spaces or unique charaters

**Base Minecraft material: (required)**

The item or block the custom item builds of off. It is recommended to use an item or block with similar or no uses to what you plan to use it for. For this reason i would recommend not to use any blocks.

**name: (optional)**

The name used for the item. Even tho this is an optimal part i don't know why you wouldn't give your new item a name that isn't Minecraft's normal name like who would make a cool new sword and just name it iron sword

> [!NOTE]
> That you can use custom colours and bold. All you have to do is <"the colour in lower caps">"item name" and for bold adding <b> or <bold> works

**lore: (optional)**

What the lore under the item's name says can be a list if you -"lore" each line of it

**model: (optional)**

what model the item uses and it supports custom models from resource pack as long as they are found in the Minecraft folder of the resource pack

**Max stack size: (optional)**

By default it's set to 64 like most Minecraft items i would not recommend sub passing it tho as it can become weird looking if you set it pass 100

**enchantments: (optional)**

What enchantments if any the item has

**tags: (optional)**

this is completely optional but allows for items to be grouped so can be used elsewhere like in recipes 

**An example item would be**
items:

  tomato_seed:
  
    material: WHEAT_SEEDS
    name: "&aTomato Seed"
    lore:
      - "Plant this on farmland."
    model: "tomato/tomato_seed"
    max-stack-size: 64
    tags: "tomato"


